package com.media.bus.app.security

import com.media.bus.app.support.LoggedIn
import com.media.bus.app.support.PartnerApiFixture
import com.media.bus.app.support.PartnerApiTestConfig
import com.media.bus.app.support.SavedMember
import com.media.bus.app.web.BusAppContextTest
import com.media.bus.app.web.answerAsEmptyRedis
import com.media.bus.app.web.siteHeader
import com.media.bus.contract.entity.member.MemberType
import com.media.bus.contract.security.LoginSite
import com.media.bus.iam.member.entity.enumerated.MemberStatus
import io.mockk.every
import io.mockk.mockk
import org.assertj.core.api.Assertions.assertThat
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
import org.springframework.data.redis.core.ValueOperations
import java.net.http.HttpResponse
import java.util.*
import javax.sql.DataSource

/** 회원 상태를 바꾸는 다섯 동작이 허용한 상태에서만 되고 이력을 남기는지 실제 요청과 DB로 확인한다 */
@BusAppContextTest
@Import(PartnerApiTestConfig::class)
@DisplayName("회원 상태 변경과 이력")
class MemberStatusSpecTest {

    @Autowired
    private lateinit var api: PartnerApiFixture

    @Autowired
    private lateinit var redisTemplate: StringRedisTemplate

    @Autowired
    private lateinit var dataSource: DataSource

    private val valueOps = mockk<ValueOperations<String, String>>(relaxUnitFun = true)

    @BeforeEach
    fun setUp() {
        api.prepareTables()
        every { redisTemplate.opsForValue() } returns valueOps
        every { valueOps.get(any()) } returns null
        every { valueOps.get(match<Any> { it.toString().startsWith("member-verify:") }) } returns "verified"
    }

    @AfterEach
    fun tearDown() = redisTemplate.answerAsEmptyRedis()

    @Nested
    @DisplayName("허용한 상태")
    inner class Allowed {

        @ParameterizedTest
        @EnumSource(MemberStatus::class, names = ["ACTIVE", "INACTIVE"])
        fun `활성과 비활성 회원을 정지하면 정지 상태가 되고 관리자가 처리한 이력이 한 줄 남는다`(before: MemberStatus) {
            val admin = api.admin()
            val target = saveMember(before)

            val response = suspendMember(target, admin)

            assertChanged(response, target, StatusChange(before, MemberStatus.SUSPENDED, SUSPEND_REASON, admin.member.id))
        }

        @Test
        fun `이미 정지된 회원을 다시 정지하면 성공하고 상태와 이력이 그대로다`() {
            val target = saveMember(MemberStatus.ACTIVE)
            val first = api.admin()
            api.assertSuccess(suspendMember(target, first))

            val response = suspendMember(target, api.admin())

            assertChanged(response, target, StatusChange(MemberStatus.ACTIVE, MemberStatus.SUSPENDED, SUSPEND_REASON, first.member.id))
        }

        @Test
        fun `정지된 회원을 해제하면 활성 상태가 되고 관리자가 처리한 이력이 한 줄 남는다`() {
            val admin = api.admin()
            val target = saveMember(MemberStatus.SUSPENDED)

            val response = unsuspendMember(target, admin)

            assertChanged(
                response,
                target,
                StatusChange(MemberStatus.SUSPENDED, MemberStatus.ACTIVE, UNSUSPEND_REASON, admin.member.id),
            )
        }

        @Test
        fun `활성 회원이 비활성화하면 비활성 상태가 되고 본인이 처리한 이력이 한 줄 남는다`() {
            val target = saveMember(MemberStatus.ACTIVE)

            val response = deactivate(target)

            assertChanged(response, target, StatusChange(MemberStatus.ACTIVE, MemberStatus.INACTIVE, DEACTIVATE_REASON, target.id))
        }

        @Test
        fun `비활성 회원이 재활성화하면 활성 상태가 되고 본인이 처리한 이력이 사유와 함께 한 줄 남는다`() {
            val target = saveMember(MemberStatus.INACTIVE)

            val response = reactivate(target)

            api.assertSuccess(response)
            assertThat(statusOf(target)).isEqualTo(MemberStatus.ACTIVE)
            val change = historyOf(target).single()
            assertThat(change.reason).isNotBlank()
            assertThat(change).isEqualTo(StatusChange(MemberStatus.INACTIVE, MemberStatus.ACTIVE, change.reason, target.id))
        }

        @ParameterizedTest
        @EnumSource(MemberStatus::class, names = ["ACTIVE", "INACTIVE", "SUSPENDED"])
        fun `탈퇴하면 탈퇴 상태가 되고 본인이 처리한 이력이 한 줄 남는다`(before: MemberStatus) {
            val target = saveMember(before)

            val response = withdraw(target)

            assertChanged(response, target, StatusChange(before, MemberStatus.WITHDRAWN, WITHDRAW_REASON, target.id))
        }

        private fun assertChanged(
            response: HttpResponse<String>,
            target: SavedMember,
            expected: StatusChange,
        ) {
            api.assertSuccess(response)
            assertThat(statusOf(target)).isEqualTo(expected.after)
            assertThat(historyOf(target)).containsExactly(expected)
        }
    }

    @Nested
    @DisplayName("허용하지 않는 상태")
    inner class Rejected {

        @Test
        fun `탈퇴한 회원의 정지는 A0013이고 상태와 이력이 그대로다`() =
            assertRejected(MemberStatus.WITHDRAWN, "A0013") { suspendMember(it, api.admin()) }

        @ParameterizedTest
        @EnumSource(MemberStatus::class, names = ["ACTIVE", "INACTIVE", "WITHDRAWN"])
        fun `정지되지 않은 회원의 해제는 A0014이고 상태와 이력이 그대로다`(before: MemberStatus) =
            assertRejected(before, "A0014") { unsuspendMember(it, api.admin()) }

        @ParameterizedTest
        @EnumSource(MemberStatus::class, names = ["INACTIVE", "SUSPENDED", "WITHDRAWN"])
        fun `활성이 아닌 회원의 비활성화는 A0013이고 상태와 이력이 그대로다`(before: MemberStatus) =
            assertRejected(before, "A0013") { deactivate(it) }

        @ParameterizedTest
        @EnumSource(MemberStatus::class, names = ["ACTIVE", "SUSPENDED", "WITHDRAWN"])
        fun `비활성이 아닌 회원의 재활성화는 00259이고 상태와 이력이 그대로다`(before: MemberStatus) =
            assertRejected(before, "00259") { reactivate(it) }

        @Test
        fun `이미 탈퇴한 회원의 탈퇴는 A0013이고 상태와 이력이 그대로다`() =
            assertRejected(MemberStatus.WITHDRAWN, "A0013") { withdraw(it) }

        private fun assertRejected(
            before: MemberStatus,
            code: String,
            request: (SavedMember) -> HttpResponse<String>,
        ) {
            val target = saveMember(before)

            val response = request(target)

            api.assertRejected(response, 400, code)
            assertThat(statusOf(target)).isEqualTo(before)
            assertThat(historyOf(target)).isEmpty()
        }
    }

    private fun saveMember(status: MemberStatus): SavedMember {
        val member = api.saveMember(MemberType.MEMBER)
        dataSource.connection.use { connection ->
            connection.createStatement().use {
                it.executeUpdate("UPDATE auth.member SET status = '${status.name}' WHERE id = '${member.id}'")
            }
        }

        return member
    }

    private fun suspendMember(target: SavedMember, admin: LoggedIn): HttpResponse<String> =
        api.send("PUT", "/admin/members/${target.id}/suspend", admin.headers, """{"reason":"$SUSPEND_REASON"}""")

    private fun unsuspendMember(target: SavedMember, admin: LoggedIn): HttpResponse<String> =
        api.send("PUT", "/admin/members/${target.id}/unsuspend", admin.headers, """{"reason":"$UNSUSPEND_REASON"}""")

    private fun deactivate(member: SavedMember): HttpResponse<String> =
        api.send("POST", "/member/deactivate", sessionOf(member), """{"reason":"$DEACTIVATE_REASON"}""")

    private fun reactivate(member: SavedMember): HttpResponse<String> = api.send(
        "POST",
        "/auth/reactivate",
        siteHeader(LoginSite.USER),
        """{"loginId":"${member.loginId}","password":"${member.password}"}""",
    )

    private fun withdraw(member: SavedMember): HttpResponse<String> = api.send("DELETE", "/member/withdraw", sessionOf(member))

    /** 방금 DB를 확인한 세션이라 회원이 활성이 아니어도 요청이 서비스까지 간다 */
    private fun sessionOf(member: SavedMember): Map<String, String> = api.loggedIn(member, MemberType.MEMBER, LoginSite.USER).headers

    private fun statusOf(member: SavedMember): MemberStatus = api.statusOf(member.id)

    private fun historyOf(member: SavedMember): List<StatusChange> = dataSource.connection.use { connection ->
        connection.createStatement().use { statement ->
            val rows = statement.executeQuery(
                "SELECT previous_status, new_status, reason, changed_by FROM auth.member_status_history WHERE member_id = '${member.id}'",
            )

            buildList {
                while (rows.next()) {
                    add(
                        StatusChange(
                            MemberStatus.valueOf(rows.getString("previous_status")),
                            MemberStatus.valueOf(rows.getString("new_status")),
                            rows.getString("reason"),
                            rows.getObject("changed_by", UUID::class.java),
                        ),
                    )
                }
            }
        }
    }

    /** 상태 이력 한 줄 */
    private data class StatusChange(
        val before: MemberStatus,
        val after: MemberStatus,
        val reason: String,
        val changedBy: UUID,
    )

    private companion object {

        const val SUSPEND_REASON = "정지 점검"
        const val UNSUSPEND_REASON = "해제 점검"
        const val DEACTIVATE_REASON = "잠시 쉼"
        const val WITHDRAW_REASON = "사용자 본인 탈퇴"
    }
}
