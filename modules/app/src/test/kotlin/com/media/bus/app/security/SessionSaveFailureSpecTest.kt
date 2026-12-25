package com.media.bus.app.security

import com.media.bus.app.support.LoggedIn
import com.media.bus.app.support.PartnerApiFixture
import com.media.bus.app.support.PartnerApiTestConfig
import com.media.bus.app.web.BusAppContextTest
import com.media.bus.app.web.answerAsEmptyRedis
import com.media.bus.contract.entity.member.MemberType
import com.media.bus.contract.security.LoginSite
import com.media.bus.iam.member.entity.enumerated.MemberStatus
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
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

/** 세션 지우기와 저장이 모두 실패하면 503이어도 상태 변경은 저장돼 있는지 실제 요청과 DB로 확인한다 */
@BusAppContextTest
@Import(PartnerApiTestConfig::class, FailingSessionStoreConfig::class)
@DisplayName("세션 저장 장애와 회원 상태 저장")
class SessionSaveFailureSpecTest {

    @Autowired
    private lateinit var api: PartnerApiFixture

    @Autowired
    private lateinit var redisTemplate: StringRedisTemplate

    @Autowired
    private lateinit var sessionStore: FailingSessionRepository

    @BeforeEach
    fun setUp() {
        api.prepareTables()
        MemoryRedis(redisTemplate)
    }

    @AfterEach
    fun tearDown() = redisTemplate.answerAsEmptyRedis()

    @Test
    fun `세션 지우기와 저장이 모두 실패하면 본인 비활성화는 503이지만 비활성 상태로 저장된다`() {
        val own = memberSession()
        api.assertSuccess(api.send("POST", "/auth/verify", own.headers, """{"password":"${own.member.password}"}"""))

        val response = sessionStore.whileFailing(SessionStorePart.DELETE, SessionStorePart.SAVE) {
            api.send("POST", "/member/deactivate", own.headers, REASON)
        }

        api.assertRejected(response, 503, "00290")
        assertThat(api.statusOf(own.member.id)).isEqualTo(MemberStatus.INACTIVE)
    }

    @Test
    fun `세션 지우기와 저장이 모두 실패하면 관리자의 정지는 503이지만 정지 상태로 저장된다`() {
        val admin = api.admin()
        val target = memberSession()

        val response = sessionStore.whileFailing(SessionStorePart.DELETE, SessionStorePart.SAVE) {
            api.send("PUT", "/admin/members/${target.member.id}/suspend", admin.headers, REASON)
        }

        api.assertRejected(response, 503, "00290")
        assertThat(api.statusOf(target.member.id)).isEqualTo(MemberStatus.SUSPENDED)
    }

    private fun memberSession(): LoggedIn = api.loggedIn(api.saveMember(MemberType.MEMBER), MemberType.MEMBER, LoginSite.USER)

    private companion object {

        const val REASON = """{"reason":"점검"}"""
    }
}

/** 메모리 세션 저장소를 [FailingSessionRepository]로 감싸 앱에 넣는 설정 */
@TestConfiguration
class FailingSessionStoreConfig {

    @Bean
    @Primary
    fun failingSessionRepository(
        @Qualifier("inMemorySessionRepository") delegate: FindByIndexNameSessionRepository<MapSession>,
    ): FailingSessionRepository = FailingSessionRepository(delegate)
}

/** 세션 저장소에서 장애를 낼 동작 */
enum class SessionStorePart { DELETE, SAVE }

/** 세션 읽기는 되고 지우기나 저장만 실패하게 만들 수 있는 세션 저장소 */
class FailingSessionRepository(
    private val delegate: FindByIndexNameSessionRepository<MapSession>,
) : FindByIndexNameSessionRepository<MapSession> {

    @Volatile
    private var failing: Set<SessionStorePart> = emptySet()

    fun <T> whileFailing(vararg parts: SessionStorePart, block: () -> T): T {
        failing = parts.toSet()

        try {
            return block()
        } finally {
            failing = emptySet()
        }
    }

    override fun createSession(): MapSession = delegate.createSession()

    override fun save(session: MapSession) {
        failIfBroken(SessionStorePart.SAVE)
        delegate.save(session)
    }

    override fun findById(id: String): MapSession? = delegate.findById(id)

    override fun deleteById(id: String) {
        failIfBroken(SessionStorePart.DELETE)
        delegate.deleteById(id)
    }

    override fun findByIndexNameAndIndexValue(indexName: String, indexValue: String): Map<String, MapSession> =
        delegate.findByIndexNameAndIndexValue(indexName, indexValue)

    private fun failIfBroken(part: SessionStorePart) {
        if (part in failing) throw QueryTimeoutException("Redis command timed out")
    }
}
