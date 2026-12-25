package com.media.bus.app.security

import com.media.bus.app.support.PartnerApiFixture
import com.media.bus.app.support.PartnerApiFixture.Companion.CHANGED_PASSWORD
import com.media.bus.app.support.PartnerApiTestConfig
import com.media.bus.app.support.SavedMember
import com.media.bus.app.web.BusAppContextTest
import com.media.bus.app.web.answerAsEmptyRedis
import com.media.bus.contract.entity.member.MemberType
import com.media.bus.contract.security.LoginSite
import com.media.bus.iam.audit.AuditAction
import com.media.bus.iam.audit.entity.AuditLogTable
import com.media.bus.iam.audit.entity.enumerated.AuditActorType
import com.media.bus.iam.audit.entity.enumerated.AuditResult
import com.media.bus.iam.member.entity.enumerated.MemberStatus
import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.exposed.v1.core.eq
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.EnumSource
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Import
import org.springframework.context.annotation.Primary
import org.springframework.dao.QueryTimeoutException
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.session.FindByIndexNameSessionRepository
import org.springframework.session.MapSession
import org.springframework.transaction.support.TransactionSynchronizationManager
import java.net.http.HttpResponse
import java.util.*
import java.util.concurrent.CopyOnWriteArrayList

/** 회원의 세션을 끝내는 작업이 세션 저장소 장애에도 결과와 감사 기록을 남기는지 실제 요청과 DB로 확인한다 */
@BusAppContextTest
@Import(PartnerApiTestConfig::class, MemberSessionEndSpecTest.SessionStoreConfig::class)
@DisplayName("회원 세션 끝내기와 감사 기록")
class MemberSessionEndSpecTest {

    @TestConfiguration
    class SessionStoreConfig {

        @Bean
        @Primary
        fun breakableSessionRepository(
            @Qualifier("inMemorySessionRepository") delegate: FindByIndexNameSessionRepository<MapSession>,
        ): BreakableSessionRepository = BreakableSessionRepository(delegate)
    }

    /** 세션 저장소에서 장애를 낼 동작 */
    enum class StorePart { FIND_BY_MEMBER, DELETE }

    /** 요청자의 세션 확인은 되고 회원의 세션 찾기나 지우기만 실패하게 만들 수 있는 세션 저장소 */
    class BreakableSessionRepository(
        private val delegate: FindByIndexNameSessionRepository<MapSession>,
    ) : FindByIndexNameSessionRepository<MapSession> {

        @Volatile
        private var broken: StorePart? = null

        val calledInTransaction: MutableList<Boolean> = CopyOnWriteArrayList()

        fun <T> whileBroken(part: StorePart, block: () -> T): T {
            broken = part

            try {
                return block()
            } finally {
                broken = null
            }
        }

        override fun createSession(): MapSession = delegate.createSession()

        override fun save(session: MapSession) = delegate.save(session)

        override fun findById(id: String): MapSession? = delegate.findById(id)

        override fun deleteById(id: String) {
            failIfBroken(StorePart.DELETE)
            delegate.deleteById(id)
        }

        override fun findByIndexNameAndIndexValue(indexName: String, indexValue: String): Map<String, MapSession> {
            failIfBroken(StorePart.FIND_BY_MEMBER)

            return delegate.findByIndexNameAndIndexValue(indexName, indexValue)
        }

        private fun failIfBroken(part: StorePart) {
            calledInTransaction += TransactionSynchronizationManager.isActualTransactionActive()
            if (broken == part) throw QueryTimeoutException("Redis command timed out")
        }
    }

    /** 회원의 세션을 끝내는 작업과 그 감사 기록 이름 */
    enum class Work(
        val action: String,
    ) {
        SUSPEND(AuditAction.MEMBER_SUSPEND),
        PARTNER_SUSPEND(AuditAction.MEMBER_SUSPEND),
        DEACTIVATE(AuditAction.MEMBER_DEACTIVATE),
        WITHDRAW(AuditAction.MEMBER_WITHDRAW),
        ROLE_CHANGE(AuditAction.ROLE_CHANGE),
        PASSWORD_CHANGE(AuditAction.PASSWORD_CHANGE),
        PASSWORD_RESET(AuditAction.PASSWORD_RESET_CONFIRM),
    }

    /** 작업 대상 회원과 로그인해 둔 세션 */
    private class Target(
        val member: SavedMember,
        val agencyId: UUID?,
        val sessions: List<Map<String, String>>,
    )

    @Autowired
    private lateinit var api: PartnerApiFixture

    @Autowired
    private lateinit var redisTemplate: StringRedisTemplate

    @Autowired
    private lateinit var sessionStore: BreakableSessionRepository

    private lateinit var redis: MemoryRedis

    @BeforeEach
    fun setUp() {
        api.prepareTables()
        redis = MemoryRedis(redisTemplate)
    }

    @AfterEach
    fun tearDown() = redisTemplate.answerAsEmptyRedis()

    @ParameterizedTest
    @CsvSource(
        "ADMIN_USER, ADMIN, ADMIN",
        "ADMIN_DEVELOPER, ADMIN, ADMIN",
        "ADMIN_MASTER, ADMIN, ADMIN",
        "MEMBER, USER, MEMBER",
        "BUSINESS, USER, MEMBER",
    )
    fun `본인 정보 수정과 비활성화와 탈퇴의 감사 주체는 회원 유형을 따른다`(
        type: MemberType,
        site: LoginSite,
        expected: AuditActorType,
    ) {
        api.saveMember(MemberType.ADMIN_MASTER)
        val modified = api.loggedIn(api.saveMember(type), type, site)
        val withdrawn = api.loggedIn(api.saveMember(type), type, site)
        verifySelf(modified.headers)
        verifySelf(withdrawn.headers)

        api.assertSuccess(api.send("POST", "/member/modify", modified.headers, """{"phoneNumber":"01099998888"}"""))
        api.assertSuccess(api.send("POST", "/member/deactivate", modified.headers, REASON))
        api.assertSuccess(api.send("DELETE", "/member/withdraw", withdrawn.headers))

        assertThat(actorTypesOf(modified.member, AuditAction.MEMBER_MODIFY)).containsExactly(expected)
        assertThat(actorTypesOf(modified.member, AuditAction.MEMBER_DEACTIVATE)).containsExactly(expected)
        assertThat(actorTypesOf(withdrawn.member, AuditAction.MEMBER_WITHDRAW)).containsExactly(expected)
    }

    @ParameterizedTest
    @EnumSource(Work::class)
    fun `평소에는 결과와 감사 기록이 남고 회원의 모든 세션이 끝난다`(work: Work) {
        val target = prepare(work)
        target.sessions.forEach(api::assertLoggedIn)

        api.assertSuccess(requestFor(work, target)())

        target.sessions.forEach(api::assertLoggedOut)
        assertSaved(work, target)
        assertAuditedOnce(work.action, target)
    }

    @ParameterizedTest
    @EnumSource(Work::class)
    fun `세션 저장소 장애여도 결과와 감사 기록이 남고 성공으로 응답한다`(work: Work) {
        StorePart.entries.forEach { part ->
            val target = prepare(work)
            val request = requestFor(work, target)

            val response = sessionStore.whileBroken(part, request)

            api.assertSuccess(response)
            assertSaved(work, target)
            assertAuditedOnce(work.action, target)
        }
    }

    @Test
    fun `강제 로그아웃은 회원의 모든 세션을 끝내고 감사 기록을 남긴다`() {
        listOf(prepareMember(), preparePartner()).forEach { target ->
            api.assertSuccess(logoutRequestFor(target)())

            target.sessions.forEach(api::assertLoggedOut)
            assertAuditedOnce(AuditAction.MEMBER_FORCE_LOGOUT, target)
        }
    }

    @Test
    fun `강제 로그아웃은 회원 행을 잠근 트랜잭션이 끝난 뒤에 세션 저장소를 부른다`() {
        listOf(prepareMember(), preparePartner()).forEach { target ->
            val request = logoutRequestFor(target)
            sessionStore.calledInTransaction.clear()

            api.assertSuccess(request())

            assertThat(sessionStore.calledInTransaction).isNotEmpty().containsOnly(false)
        }
    }

    @ParameterizedTest
    @EnumSource(StorePart::class)
    fun `세션 저장소 장애면 강제 로그아웃은 실패하고 감사 기록이 없다`(part: StorePart) {
        listOf(prepareMember(), preparePartner()).forEach { target ->
            val response = sessionStore.whileBroken(part, logoutRequestFor(target))

            api.assertRejected(response, 503, "00290")
            assertThat(auditResultsOf(AuditAction.MEMBER_FORCE_LOGOUT, target)).isEmpty()
        }
    }

    private fun prepare(work: Work): Target = if (work == Work.PARTNER_SUSPEND) preparePartner() else prepareMember()

    private fun prepareMember(): Target {
        val member = api.saveMember(MemberType.MEMBER)

        return Target(member, null, List(2) { api.loggedIn(member, MemberType.MEMBER, LoginSite.USER).headers })
    }

    private fun preparePartner(): Target {
        val agencyId = api.saveAgency()
        val partner = api.createPartner(agencyId)

        return Target(partner, agencyId, List(2) { api.loggedIn(partner, MemberType.PARTNER, LoginSite.ADMIN).headers })
    }

    /** 본인 확인이나 토큰 발급까지 마치고, 부르면 작업을 요청하는 함수를 돌려준다 */
    private fun requestFor(work: Work, target: Target): () -> HttpResponse<String> {
        val id = target.member.id
        val own = target.sessions.first()

        return when (work) {
            Work.SUSPEND -> adminRequest("PUT", "/admin/members/$id/suspend", REASON)

            Work.PARTNER_SUSPEND -> adminRequest("PUT", "/admin/sales/agency/${target.agencyId}/accounts/$id/suspend", REASON)

            Work.ROLE_CHANGE -> adminRequest("PUT", "/admin/authorization/members/$id/role", """{"roleName":"BUSINESS"}""")

            Work.DEACTIVATE -> {
                verifySelf(own)
                ({ api.send("POST", "/member/deactivate", own, REASON) })
            }

            Work.WITHDRAW -> {
                verifySelf(own)
                ({ api.send("DELETE", "/member/withdraw", own) })
            }

            Work.PASSWORD_CHANGE -> ({ api.changePassword(own, target.member.password, CHANGED_PASSWORD) })

            Work.PASSWORD_RESET -> {
                val body = """{"token":"${issueResetToken(target.member)}","newPassword":"$CHANGED_PASSWORD"}"""
                ({ api.send("POST", "/auth/password-reset/confirm", emptyMap(), body) })
            }
        }
    }

    private fun logoutRequestFor(target: Target): () -> HttpResponse<String> {
        val members = target.agencyId?.let { "/admin/sales/agency/$it/accounts" } ?: "/admin/members"

        return adminRequest("POST", "$members/${target.member.id}/logout")
    }

    private fun adminRequest(
        method: String,
        path: String,
        body: String? = null,
    ): () -> HttpResponse<String> {
        val admin = api.admin().headers

        return { api.send(method, path, admin, body) }
    }

    private fun verifySelf(headers: Map<String, String>) =
        api.assertSuccess(api.send("POST", "/auth/verify", headers, """{"password":"${PartnerApiFixture.PASSWORD}"}"""))

    private fun issueResetToken(member: SavedMember): String = redis.resetTokensBy {
        api.assertSuccess(api.send("POST", "/auth/password-reset/request", emptyMap(), """{"loginId":"${member.loginId}"}"""))
    }.single()

    private fun assertSaved(work: Work, target: Target) {
        val member = target.member

        when (work) {
            Work.SUSPEND, Work.PARTNER_SUSPEND -> assertThat(api.statusOf(member.id)).isEqualTo(MemberStatus.SUSPENDED)

            Work.DEACTIVATE -> assertThat(api.statusOf(member.id)).isEqualTo(MemberStatus.INACTIVE)

            Work.WITHDRAW -> assertThat(api.statusOf(member.id)).isEqualTo(MemberStatus.WITHDRAWN)

            Work.ROLE_CHANGE -> assertThat(api.roleOf(member.id)).isEqualTo(MemberType.BUSINESS.name)

            Work.PASSWORD_CHANGE, Work.PASSWORD_RESET ->
                api.assertSuccess(api.requestLogIn(member.loginId, CHANGED_PASSWORD, LoginSite.USER))
        }
    }

    private fun assertAuditedOnce(action: String, target: Target) {
        assertThat(auditResultsOf(action, target)).containsExactly(AuditResult.SUCCESS)
    }

    private fun auditResultsOf(action: String, target: Target): List<AuditResult> =
        api.auditRows { AuditLogTable.targetId eq target.member.id.toString() }.filter { it.action == action }.map { it.result }

    private fun actorTypesOf(member: SavedMember, action: String): List<AuditActorType> =
        api.auditRows { AuditLogTable.actorId eq member.id.toString() }.filter { it.action == action }.map { it.actorType }

    private companion object {

        const val REASON = """{"reason":"점검"}"""
    }
}
