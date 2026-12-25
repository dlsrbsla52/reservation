package com.media.bus.app.security

import com.media.bus.app.support.BulkheadProbe
import com.media.bus.app.support.awaitState
import com.media.bus.app.web.BusAppContextTest
import com.media.bus.app.web.logIn
import com.media.bus.content.dto.NoticeCommand
import com.media.bus.content.entity.NoticeEntity
import com.media.bus.content.entity.NoticeImageTable
import com.media.bus.content.entity.NoticeTable
import com.media.bus.contract.entity.member.MemberType
import com.media.bus.contract.security.LoginSite
import com.media.bus.contract.security.MemberPrincipal
import com.media.bus.reservation.reservation.entity.ReservationTable
import io.github.resilience4j.bulkhead.BulkheadRegistry
import io.github.resilience4j.bulkhead.annotation.Bulkhead
import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.exposed.v1.jdbc.SchemaUtils
import org.jetbrains.exposed.v1.jdbc.transactions.TransactionManager
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.beans.factory.annotation.Value
import org.springframework.http.HttpMethod
import org.springframework.session.FindByIndexNameSessionRepository
import org.springframework.session.MapSession
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.util.*
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** 로그인 없이 부르는 홈페이지 조회가 몰려도 예약이 동작하는지 확인한다 */
@BusAppContextTest
@DisplayName("공개 콘텐츠 조회 폭주")
class PublicContentLoadTest {

    @Autowired
    private lateinit var sessionRepository: FindByIndexNameSessionRepository<MapSession>

    @Autowired
    private lateinit var transactionManager: PlatformTransactionManager

    @Autowired
    @Qualifier("requestMappingHandlerMapping")
    private lateinit var handlerMapping: RequestMappingHandlerMapping

    @Autowired
    private lateinit var bulkheadRegistry: BulkheadRegistry

    @Value("\${local.server.port}")
    private var port: Int = 0

    private val http = HttpClient.newHttpClient()
    private lateinit var noticeId: UUID

    @BeforeEach
    fun setUp() {
        noticeId = TransactionTemplate(transactionManager).execute {
            listOf("content", "reservation").forEach { TransactionManager.current().exec("CREATE SCHEMA IF NOT EXISTS $it") }
            SchemaUtils.create(NoticeTable, NoticeImageTable, ReservationTable)
            NoticeEntity.create(NoticeCommand(title = "공지", body = "본문", pinned = false, visible = true)).id.value
        }
    }

    @Test
    fun `공지 조회가 DB에서 막혀 밀려도 예약 조회는 성공하고 넘친 공지 조회만 429다`() {
        val session = sessionRepository.logIn(
            MemberPrincipal(UUID.randomUUID(), MemberType.MEMBER, true, emptySet(), LoginSite.USER),
        )

        val reads = BulkheadProbe(bulkheadRegistry, "publicContent")

        val (notices, reservation) = whileNoticeLocked {
            val notices = List(30) { get("/api/v1/content/notice/detail?id=$noticeId") }
            awaitState("공지 조회가 자리를 다 채우고 나머지는 밀려난 상태", reads) { reads.decided == notices.size && reads.full }
            notices to get("/api/v1/reservation/me", session).join()
        }

        assertThat(reservation.statusCode()).isEqualTo(200)
        val statuses = notices.map { it.join().statusCode() }
        assertThat(statuses).contains(429)
        assertThat(get("/api/v1/content/notice/detail?id=$noticeId").join().statusCode()).isEqualTo(200)
    }

    @Test
    fun `홈페이지 조회 API는 모두 동시 처리 수가 제한돼 있다`() {
        val publicReads = handlerMapping.handlerMethods.filterKeys { mapping ->
            HttpMethod.GET.name() in mapping.methodsCondition.methods.map { it.name } &&
                mapping.patternValues.any { ApiPathPolicy.isPublic("GET", it) && it.startsWith("/api/v1/content") }
        }.values

        assertThat(publicReads).hasSize(5)
        assertThat(publicReads).allMatch { it.beanType.getAnnotation(Bulkhead::class.java)?.name == "publicContent" }
    }

    /** 공지 행을 잠가 조회수 갱신을 멈춰 세운 채 블록을 실행한다. */
    private fun <T> whileNoticeLocked(block: () -> T): T {
        val locked = CountDownLatch(1)
        val release = CountDownLatch(1)
        val holder = CompletableFuture.runAsync {
            TransactionTemplate(transactionManager).executeWithoutResult {
                NoticeEntity[noticeId].viewCount = 100
                NoticeEntity[noticeId].flush()
                locked.countDown()
                release.await(10, TimeUnit.SECONDS)
            }
        }
        assertThat(locked.await(5, TimeUnit.SECONDS)).isTrue()

        try {
            return block()
        } finally {
            release.countDown()
            holder.join()
        }
    }

    private fun get(path: String, headers: Map<String, String> = emptyMap()): CompletableFuture<HttpResponse<String>> {
        val request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:$port$path")).GET()
        headers.forEach { (name, value) -> request.header(name, value) }

        return http.sendAsync(request.build(), HttpResponse.BodyHandlers.ofString())
    }
}
