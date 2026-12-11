package com.media.bus.app.security

import com.media.bus.app.web.BusAppContextTest
import com.media.bus.app.web.logIn
import com.media.bus.contract.entity.member.MemberType
import com.media.bus.contract.security.LoginSite
import com.media.bus.contract.security.MemberPrincipal
import com.media.bus.iam.audit.entity.AuditLogTable
import com.media.bus.iam.audit.entity.enumerated.AuditActorType
import com.media.bus.iam.audit.service.AuditLogService
import com.media.bus.iam.member.entity.MemberEntity
import com.media.bus.iam.member.entity.MemberTable
import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.SchemaUtils
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.transactions.TransactionManager
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.beans.factory.annotation.Value
import org.springframework.session.FindByIndexNameSessionRepository
import org.springframework.session.MapSession
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.TransactionDefinition
import org.springframework.transaction.support.TransactionTemplate
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.util.*

/** 감사 로그와 원래 작업의 트랜잭션이 서로 영향을 주지 않는지 실제 DB로 확인한다. 저장 실패는 대상 ID를 컬럼보다 길게 넣어 만든다 */
@BusAppContextTest
@DisplayName("감사 로그와 트랜잭션")
class AuditLogTransactionTest {

    @Autowired
    private lateinit var auditLogService: AuditLogService

    @Autowired
    private lateinit var sessionRepository: FindByIndexNameSessionRepository<MapSession>

    @Autowired
    private lateinit var transactionManager: PlatformTransactionManager

    @Value("\${local.server.port}")
    private var port: Int = 0

    private val actorId = UUID.randomUUID()

    @BeforeEach
    fun setUp() {
        inTransaction {
            listOf("auth", "audit").forEach { TransactionManager.current().exec("CREATE SCHEMA IF NOT EXISTS $it") }
            SchemaUtils.create(MemberTable, AuditLogTable)
        }
    }

    @Test
    fun `기록을 저장하지 못해도 요청이 500이 되지 않는다`() {
        val login = sessionRepository.logIn(MemberPrincipal(actorId, MemberType.MEMBER, true, emptySet(), LoginSite.USER))
        val request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:$port/api/v1/auth/sessions/$TOO_LONG")).DELETE()
        login.forEach { (name, value) -> request.header(name, value) }

        val response = HttpClient.newHttpClient().send(request.build(), HttpResponse.BodyHandlers.ofString())

        assertThat(response.statusCode()).isEqualTo(200)
        assertThat(countAuditLogs()).isZero()
    }

    @Test
    fun `기록을 저장하지 못해도 원래 작업은 저장된다`() {
        val memberId = inTransaction {
            val loginId = "user_${UUID.randomUUID().toString().take(8)}"
            val member = MemberEntity.create(loginId, "encoded", "$loginId@example.com", "01012345678", null, "홍길동")
            auditLogService.success(actorId, AuditActorType.ADMIN, "TEST", targetId = TOO_LONG)
            member.id.value
        }

        assertThat(inTransaction { MemberEntity[memberId].loginId }).startsWith("user_")
        assertThat(countAuditLogs()).isZero()
    }

    @Test
    fun `트랜잭션 밖에서는 바로 기록한다`() {
        auditLogService.success(actorId, AuditActorType.ADMIN, "TEST", targetId = "target")

        assertThat(countAuditLogs()).isEqualTo(1)
    }

    @Test
    fun `성공은 커밋된 뒤에 기록하고 롤백되면 기록하지 않는다`() {
        inTransaction {
            auditLogService.success(actorId, AuditActorType.ADMIN, "TEST", targetId = "committed")
            assertThat(recordedTargets()).isEmpty()
        }
        assertThat(recordedTargets()).containsExactly("committed")

        runCatching {
            inTransaction<Unit> {
                auditLogService.success(actorId, AuditActorType.ADMIN, "TEST", targetId = "rolled-back")
                throw IllegalStateException()
            }
        }
        assertThat(recordedTargets()).containsExactly("committed")
    }

    @Test
    fun `읽기 전용 트랜잭션에서도 성공을 기록한다`() {
        TransactionTemplate(transactionManager).apply { isReadOnly = true }.execute {
            MemberEntity.all().count()
            auditLogService.adminAction(actorId, "TEST", "MEMBER", "read-only", "count" to 1)
        }

        assertThat(recordedTargets()).containsExactly("read-only")
    }

    @Test
    fun `실패는 롤백돼도 기록이 남는다`() {
        runCatching {
            inTransaction<Unit> {
                auditLogService.failure(actorId, AuditActorType.MEMBER, "TEST", targetId = "failed")
                throw IllegalStateException()
            }
        }

        assertThat(recordedTargets()).containsExactly("failed")
    }

    private fun recordedTargets(): List<String?> = inNewTransaction {
        AuditLogTable.selectAll().where { AuditLogTable.actorId eq actorId.toString() }.map { it[AuditLogTable.targetId] }
    }

    private fun <T : Any> inNewTransaction(block: () -> T): T =
        TransactionTemplate(transactionManager).apply { propagationBehavior = TransactionDefinition.PROPAGATION_REQUIRES_NEW }
            .execute { block() }

    private fun countAuditLogs(): Long = inTransaction {
        AuditLogTable.selectAll().where { AuditLogTable.actorId eq actorId.toString() }.count()
    }

    private fun <T : Any> inTransaction(block: () -> T): T = TransactionTemplate(transactionManager).execute { block() }

    private companion object {
        val TOO_LONG = "x".repeat(200)
    }
}
