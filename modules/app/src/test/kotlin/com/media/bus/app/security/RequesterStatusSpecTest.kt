package com.media.bus.app.security

import com.media.bus.app.support.LoggedIn
import com.media.bus.app.support.PartnerApiFixture
import com.media.bus.app.support.PartnerApiFixture.Companion.MEMBER_NAME
import com.media.bus.app.support.PartnerApiFixture.Companion.PASSWORD
import com.media.bus.app.support.PartnerApiFixture.Companion.PHONE_NUMBER
import com.media.bus.app.support.PartnerApiFixture.Companion.TEMPORARY_PASSWORD
import com.media.bus.app.support.PartnerApiTestConfig
import com.media.bus.app.support.SavedMember
import com.media.bus.app.web.BusAppContextTest
import com.media.bus.app.web.answerAsEmptyRedis
import com.media.bus.contract.entity.member.MemberType
import com.media.bus.contract.security.LoginSite
import com.media.bus.iam.member.entity.MemberEntity
import com.media.bus.iam.member.entity.MemberStatusHistoryEntity
import com.media.bus.iam.member.entity.MemberStatusHistoryTable
import com.media.bus.iam.member.entity.enumerated.MemberStatus
import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.exposed.v1.core.eq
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
import java.time.Duration
import java.time.Instant
import java.util.*

/** 정지된 관리자와 회원의 남은 세션이나 토큰으로 할 수 있는 일이 없는지 실제 요청과 DB로 확인한다 */
@BusAppContextTest
@Import(PartnerApiTestConfig::class, FailingSessionStoreConfig::class)
@DisplayName("요청한 관리자의 상태와 정지 뒤에 남은 세션")
class RequesterStatusSpecTest {

    @Autowired
    private lateinit var api: PartnerApiFixture

    @Autowired
    private lateinit var redisTemplate: StringRedisTemplate

    @Autowired
    private lateinit var sessionStore: FailingSessionRepository

    private lateinit var redis: MemoryRedis

    @BeforeEach
    fun setUp() {
        api.prepareTables()
        redis = MemoryRedis(redisTemplate)
    }

    @AfterEach
    fun tearDown() = redisTemplate.answerAsEmptyRedis()

    /** 관리자가 다른 회원의 계정을 바꾸는 요청 */
    enum class Work(
        val targetType: MemberType,
        val targetStatus: MemberStatus,
    ) {
        SUSPEND(MemberType.MEMBER, MemberStatus.ACTIVE),
        SUSPEND_AGAIN(MemberType.MEMBER, MemberStatus.SUSPENDED),
        UNSUSPEND(MemberType.MEMBER, MemberStatus.SUSPENDED),
        ROLE_CHANGE(MemberType.MEMBER, MemberStatus.ACTIVE),
        PASSWORD_RESET(MemberType.MEMBER, MemberStatus.ACTIVE),
        PARTNER_SUSPEND(MemberType.PARTNER, MemberStatus.ACTIVE),
        PARTNER_SUSPEND_AGAIN(MemberType.PARTNER, MemberStatus.SUSPENDED),
        PARTNER_UNSUSPEND(MemberType.PARTNER, MemberStatus.SUSPENDED),
    }

    @Nested
    @DisplayName("본인 정지 해제")
    inner class SelfUnsuspend {

        @Test
        fun `활성 최고 관리자가 본인의 정지를 해제하면 A0068이고 상태와 이력이 그대로다`() {
            val master = api.admin()

            assertUnchangedBy(master.member) {
                api.assertRejected(unsuspend(accountOf(master), master), 400, "A0068")
            }
        }

        @Test
        fun `정지된 최고 관리자가 남은 세션으로 본인의 정지를 해제하면 A0068이고 정지 상태로 남는다`() {
            val suspended = api.admin()
            suspendLeavingSessions(accountOf(suspended), api.admin())
            api.assertLoggedIn(suspended.headers)

            assertUnchangedBy(suspended.member) {
                api.assertRejected(unsuspend(accountOf(suspended), suspended), 400, "A0068")
            }

            assertThat(api.statusOf(suspended.member.id)).isEqualTo(MemberStatus.SUSPENDED)
        }
    }

    @Nested
    @DisplayName("활성이 아닌 요청자")
    inner class InactiveRequester {

        @ParameterizedTest
        @EnumSource(Work::class)
        fun `활성이 아닌 최고 관리자의 남은 세션으로 다른 회원을 바꾸면 A0069이고 대상이 그대로다`(work: Work) {
            NOT_ACTIVE.forEach { status ->
                val requester = masterWithLeftoverSession(status)
                val target = saveAccount(work.targetType, work.targetStatus)

                assertUnchangedBy(target.member) {
                    api.assertRejected(send(work, target, requester), 403, "A0069")
                }
            }
        }

        @ParameterizedTest
        @EnumSource(MemberStatus::class, names = ["ACTIVE"], mode = EnumSource.Mode.EXCLUDE)
        fun `활성이 아닌 최고 관리자의 남은 세션으로 관리자 계정을 만들면 A0069이고 계정이 생기지 않는다`(status: MemberStatus) {
            val requester = masterWithLeftoverSession(status)
            val loginId = api.newLoginId()
            val body = """{"loginId":"$loginId","password":"$PASSWORD","email":"${api.emailOf(loginId)}",""" +
                """"phoneNumber":"$PHONE_NUMBER","memberName":"$MEMBER_NAME","memberType":"ADMIN_MASTER"}"""

            api.assertRejected(api.send("POST", "/admin/members", requester.headers, body), 403, "A0069")

            assertThat(api.existsLoginId(loginId)).isFalse()
        }

        private fun send(
            work: Work,
            target: Account,
            requester: LoggedIn,
        ): HttpResponse<String> = when (work) {
            Work.SUSPEND, Work.SUSPEND_AGAIN, Work.PARTNER_SUSPEND, Work.PARTNER_SUSPEND_AGAIN -> suspendAccount(target, requester)

            Work.UNSUSPEND, Work.PARTNER_UNSUSPEND -> unsuspend(target, requester)

            Work.ROLE_CHANGE -> api.send(
                "PUT",
                "/admin/authorization/members/${target.member.id}/role",
                requester.headers,
                """{"roleName":"BUSINESS"}""",
            )

            Work.PASSWORD_RESET -> api.send(
                "POST",
                "/admin/members/${target.member.id}/temporary-password",
                requester.headers,
                """{"password":"$TEMPORARY_PASSWORD"}""",
            )
        }

        private fun masterWithLeftoverSession(status: MemberStatus): LoggedIn {
            val master = api.admin()

            if (status == MemberStatus.SUSPENDED) {
                suspendLeavingSessions(accountOf(master), api.admin())
            } else {
                changeStatus(master.member, status)
            }

            assertThat(api.statusOf(master.member.id)).isEqualTo(status)

            return master
        }
    }

    @Nested
    @DisplayName("정지와 재정지")
    inner class SuspendAgain {

        @ParameterizedTest
        @EnumSource(MemberType::class, names = ["MEMBER", "ADMIN_MASTER", "PARTNER"])
        fun `정지된 회원을 다른 관리자가 다시 정지하면 처음 이력과 비밀번호 버전이 그대로이고 남은 세션이 끊긴다`(type: MemberType) {
            val target = saveAccount(type)
            val leftover = sessionOf(target)
            val first = api.admin()
            suspendLeavingSessions(target, first)
            api.assertLoggedIn(leftover)

            assertUnchangedBy(target.member) {
                api.assertSuccess(suspendAccount(target, api.admin(), "다시 정지"))
            }

            assertThat(stateOf(target.member).status).isEqualTo(MemberStatus.SUSPENDED)
            assertThat(stateOf(target.member).history)
                .containsExactly(StatusChange(MemberStatus.ACTIVE, MemberStatus.SUSPENDED, FIRST_REASON, first.member.id))
            api.assertLoggedOut(leftover)
        }

        @Test
        fun `정지된 최고 관리자가 본인을 다시 정지하면 A0011이고 그대로다`() {
            val suspended = api.admin()
            suspendLeavingSessions(accountOf(suspended), api.admin())

            assertUnchangedBy(suspended.member) {
                api.assertRejected(suspendAccount(accountOf(suspended), suspended), 400, "A0011")
            }
        }

        @Test
        fun `탈퇴한 회원의 정지는 A0013이고 그대로다`() {
            val target = saveAccount(MemberType.MEMBER, MemberStatus.WITHDRAWN)

            assertUnchangedBy(target.member) {
                api.assertRejected(suspendAccount(target, api.admin()), 400, "A0013")
            }
        }

        @Test
        fun `비활성 회원을 정지하면 정지 상태가 되고 이력이 한 줄 남는다`() {
            val admin = api.admin()
            val target = saveAccount(MemberType.MEMBER, MemberStatus.INACTIVE)

            api.assertSuccess(suspendAccount(target, admin))

            assertThat(stateOf(target.member).status).isEqualTo(MemberStatus.SUSPENDED)
            assertThat(stateOf(target.member).history)
                .containsExactly(StatusChange(MemberStatus.INACTIVE, MemberStatus.SUSPENDED, FIRST_REASON, admin.member.id))
        }
    }

    @Nested
    @DisplayName("정지했다가 해제한 뒤")
    inner class AfterUnsuspend {

        @ParameterizedTest
        @EnumSource(MemberType::class, names = ["MEMBER", "ADMIN_MASTER", "PARTNER"])
        fun `정지 전에 만든 세션은 DB를 다시 확인할 때 끊기고 해제한 뒤에 만든 세션은 유지된다`(type: MemberType) {
            val target = saveAccount(type)
            val beforeSuspension = sessionOf(target, STALE)
            suspendLeavingSessions(target, api.admin())
            api.assertSuccess(unsuspend(target, api.admin()))
            assertThat(api.statusOf(target.member.id)).isEqualTo(MemberStatus.ACTIVE)

            api.assertLoggedOut(beforeSuspension)
            api.assertLoggedIn(sessionOf(target, STALE))
        }

        @Test
        fun `정지 전에 발급한 재설정 토큰은 A0008이고 원래 비밀번호로 로그인된다`() {
            val target = saveAccount(MemberType.MEMBER)
            val member = target.member
            val token = redis.resetTokensBy {
                api.assertSuccess(api.send("POST", "/auth/password-reset/request", emptyMap(), """{"loginId":"${member.loginId}"}"""))
            }.single()
            api.assertSuccess(suspendAccount(target, api.admin()))
            api.assertSuccess(unsuspend(target, api.admin()))

            assertUnchangedBy(member) {
                val body = """{"token":"$token","newPassword":"$RESET_PASSWORD"}"""
                api.assertRejected(api.send("POST", "/auth/password-reset/confirm", emptyMap(), body), 400, "A0008")
            }

            api.assertSuccess(api.requestLogIn(member.loginId, member.password, LoginSite.USER))
        }
    }

    /** 세션 지우기만 실패하게 만들고 정지해 대상의 세션을 남긴다 */
    private fun suspendLeavingSessions(target: Account, requester: LoggedIn) {
        val response = sessionStore.whileFailing(SessionStorePart.DELETE) { suspendAccount(target, requester) }

        api.assertSuccess(response)
        assertThat(api.statusOf(target.member.id)).isEqualTo(MemberStatus.SUSPENDED)
    }

    private fun suspendAccount(
        target: Account,
        requester: LoggedIn,
        reason: String = FIRST_REASON,
    ): HttpResponse<String> =
        api.send("PUT", "${target.membersPath}/${target.member.id}/suspend", requester.headers, """{"reason":"$reason"}""")

    private fun unsuspend(target: Account, requester: LoggedIn): HttpResponse<String> =
        api.send("PUT", "${target.membersPath}/${target.member.id}/unsuspend", requester.headers, """{"reason":"해제 점검"}""")

    /** 계정을 만들고 DB에서 상태만 바꾼다. 파트너는 새 회사에 연결한다 */
    private fun saveAccount(type: MemberType, status: MemberStatus = MemberStatus.ACTIVE): Account {
        val account = if (type == MemberType.PARTNER) {
            val agencyId = api.saveAgency()
            Account(api.createPartner(agencyId), type, api.accountsPath(agencyId))
        } else {
            Account(api.saveMember(type), type, MEMBERS_PATH)
        }
        changeStatus(account.member, status)

        return account
    }

    private fun accountOf(master: LoggedIn) = Account(master.member, MemberType.ADMIN_MASTER, MEMBERS_PATH)

    private fun sessionOf(target: Account, checkedAt: Instant = Instant.now()): Map<String, String> {
        val site = if (target.type == MemberType.MEMBER) LoginSite.USER else LoginSite.ADMIN

        return api.loggedIn(target.member, target.type, site, checkedAt = checkedAt).headers
    }

    private fun changeStatus(member: SavedMember, status: MemberStatus) = api.inTransaction { MemberEntity[member.id].status = status }

    private fun assertUnchangedBy(member: SavedMember, request: () -> Unit) {
        val before = stateOf(member)

        request()

        assertThat(stateOf(member)).isEqualTo(before)
    }

    private fun stateOf(member: SavedMember): AccountState {
        val role = api.roleOf(member.id)

        return api.inTransaction {
            val history = MemberStatusHistoryEntity.find { MemberStatusHistoryTable.memberId eq member.id }
                .map { StatusChange(it.previousStatus, it.newStatus, it.reason, it.changedById.value) }
            val entity = MemberEntity[member.id]
            AccountState(entity.status, role, entity.password, entity.passwordRevision, entity.passwordChangeRequired, history)
        }
    }

    /** 테스트가 다루는 계정과 그 계정을 관리하는 API 경로 */
    private class Account(
        val member: SavedMember,
        val type: MemberType,
        val membersPath: String,
    )

    /** 거절된 요청이 바꾸면 안 되는 계정 상태 */
    private data class AccountState(
        val status: MemberStatus,
        val role: String,
        val password: String,
        val passwordRevision: UUID?,
        val passwordChangeRequired: Boolean,
        val history: List<StatusChange>,
    )

    /** 상태 이력 한 줄 */
    private data class StatusChange(
        val before: MemberStatus,
        val after: MemberStatus,
        val reason: String,
        val changedBy: UUID,
    )

    private companion object {

        const val MEMBERS_PATH = "/admin/members"
        const val FIRST_REASON = "첫 정지"
        const val RESET_PASSWORD = "ResetPass123!"
        val NOT_ACTIVE = MemberStatus.entries - MemberStatus.ACTIVE
        val STALE: Instant = Instant.now() - Duration.ofMinutes(30)
    }
}
