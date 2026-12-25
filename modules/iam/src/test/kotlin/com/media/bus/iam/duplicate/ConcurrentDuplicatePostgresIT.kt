package com.media.bus.iam.duplicate

import com.media.bus.common.exceptions.BusinessException
import com.media.bus.common.test.PostgresTestDatabase
import com.media.bus.contract.entity.member.MemberType
import com.media.bus.iam.admin.dto.CreateAdminMemberRequest
import com.media.bus.iam.admin.facade.AdminMemberFacade
import com.media.bus.iam.audit.AuditAction
import com.media.bus.iam.member.entity.MemberEntity
import com.media.bus.iam.partner.dto.CreatePartnerAccountRequest
import com.media.bus.iam.partner.facade.PartnerAccountFacade
import com.media.bus.iam.sales.entity.SalesAgencyEntity
import com.media.bus.iam.sales.zone.dto.CreateSalesZoneRequest
import com.media.bus.iam.sales.zone.entity.SalesZoneEntity
import com.media.bus.iam.sales.zone.entity.enums.ZoneType
import com.media.bus.iam.sales.zone.facade.AdminSalesZoneFacade
import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.exposed.v1.core.DatabaseConfig
import org.jetbrains.exposed.v1.dao.flushCache
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable
import org.springframework.context.annotation.AnnotationConfigApplicationContext
import org.springframework.jdbc.datasource.DriverManagerDataSource
import java.sql.DriverManager
import java.sql.SQLException
import java.time.Duration
import java.util.*
import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/** 같은 값을 동시에 등록하면 하나만 저장되고 나머지는 500이 아니라 중복 코드(409)이며 실패한 요청은 아무것도 남기지 않는지 실제 PostgreSQL로 확인한다(기본 비활성) */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@EnabledIfEnvironmentVariable(named = "IAM_IT_JDBC_URL", matches = ".+")
@DisplayName("동시 중복 등록 PostgreSQL 검증")
class ConcurrentDuplicatePostgresIT {

    private lateinit var database: PostgresTestDatabase
    private lateinit var db: Database
    private lateinit var context: AnnotationConfigApplicationContext
    private lateinit var zoneFacade: AdminSalesZoneFacade
    private lateinit var partnerFacade: PartnerAccountFacade
    private lateinit var adminFacade: AdminMemberFacade

    @BeforeAll
    fun setUp() {
        database = PostgresTestDatabase.create("IAM", "iam_it_duplicate", "db/changelog/iam/db.changelog-master.xml")
        db = Database.connect(
            url = database.url,
            driver = "org.postgresql.Driver",
            user = database.user,
            password = database.password,
            databaseConfig = DatabaseConfig { defaultMaxAttempts = 1 },
        )
        context = duplicateTestContext(DriverManagerDataSource(database.url, database.user, database.password))
        zoneFacade = context.getBean(AdminSalesZoneFacade::class.java)
        partnerFacade = context.getBean(PartnerAccountFacade::class.java)
        adminFacade = context.getBean(AdminMemberFacade::class.java)
    }

    @AfterAll
    fun tearDown() {
        if (::context.isInitialized) context.close()
        if (::database.isInitialized) database.close()
    }

    @Test
    fun `같은 이름의 판매 구역을 동시에 만들면 매번 하나만 저장되고 나머지는 모두 A0061(409)이며 감사 로그도 저장된 구역 것만 남는다`() {
        val rounds = List(ROUNDS) {
            val adminId = UUID.randomUUID()
            val name = newZoneName()

            val outcomes = race { zoneFacade.create(adminId, CreateSalesZoneRequest(name, ZoneType.STAFF, null)) }

            resultOf(
                outcomes,
                "이름이 같은 구역" to count("SELECT count(*) FROM auth.sales_zone WHERE name = ?", name),
                "감사 로그" to auditCount(adminId),
                "저장된 구역의 감사 로그" to count(
                    "SELECT count(*) FROM audit.audit_log a JOIN auth.sales_zone z ON a.target_id = z.id::text " +
                        "WHERE a.actor_id = ? AND a.action = ? AND z.name = ?",
                    adminId.toString(),
                    AuditAction.SALES_ZONE_CREATE,
                    name,
                ),
            )
        }

        assertThat(rounds).containsOnly(
            expectedRace("A0061/409", "이름이 같은 구역" to 1, "감사 로그" to 1, "저장된 구역의 감사 로그" to 1),
        )
    }

    @Test
    fun `여러 구역의 이름을 동시에 같은 이름으로 바꾸면 매번 하나만 바뀌고 나머지는 모두 A0061(409)이며 이름도 감사 로그도 그대로다`() {
        val rounds = List(ROUNDS) {
            val adminId = UUID.randomUUID()
            val zones = transaction(db) {
                List(CONCURRENCY) { SalesZoneEntity.create(newZoneName(), ZoneType.STAFF, null, adminId).let { it.id.value to it.name } }
            }
            val name = newZoneName()

            val outcomes = race { index -> zoneFacade.rename(adminId, zones[index].first, name) }

            val winner = zones.getOrNull(outcomes.indexOf(null))?.first
            resultOf(
                outcomes,
                "새 이름의 구역" to count("SELECT count(*) FROM auth.sales_zone WHERE name = ?", name),
                "이긴 요청의 구역" to (winner?.let { count("SELECT count(*) FROM auth.sales_zone WHERE id = ? AND name = ?", it, name) } ?: 0),
                "이름이 그대로인 구역" to zones.sumOf { (id, old) -> count("SELECT count(*) FROM auth.sales_zone WHERE id = ? AND name = ?", id, old) },
                "감사 로그" to auditCount(adminId),
                "이긴 요청의 감사 로그" to auditCount(adminId, AuditAction.SALES_ZONE_CHANGE, winner),
            )
        }

        assertThat(rounds).containsOnly(
            expectedRace(
                "A0061/409",
                "새 이름의 구역" to 1,
                "이긴 요청의 구역" to 1,
                "이름이 그대로인 구역" to CONCURRENCY - 1,
                "감사 로그" to 1,
                "이긴 요청의 감사 로그" to 1,
            ),
        )
    }

    @Test
    fun `같은 이름의 구역이 커밋되기 전에 그 이름으로 만들거나 바꾸면 그 커밋을 기다린 뒤 A0061(409)이고 아무것도 남기지 않는다`() {
        val adminId = UUID.randomUUID()
        val (zoneId, oldName) = transaction(db) {
            SalesZoneEntity.create(newZoneName(), ZoneType.STAFF, null, adminId).let {
                it.id.value to
                    it.name
            }
        }
        val createName = newZoneName()
        val renameName = newZoneName()

        val created = whileUncommitted({ SalesZoneEntity.create(createName, ZoneType.COMMON, null, adminId) }) {
            zoneFacade.create(adminId, CreateSalesZoneRequest(createName, ZoneType.STAFF, null))
        }
        val renamed = whileUncommitted({ SalesZoneEntity.create(renameName, ZoneType.COMMON, null, adminId) }) {
            zoneFacade.rename(adminId, zoneId, renameName)
        }

        assertThat(listOf(created, renamed)).containsExactly(Pending(true, "A0061/409"), Pending(true, "A0061/409"))
        assertThat(count("SELECT count(*) FROM auth.sales_zone WHERE name IN (?, ?) AND zone_type = 'STAFF'", createName, renameName)).isZero()
        assertThat(count("SELECT count(*) FROM auth.sales_zone WHERE id = ? AND name = ?", zoneId, oldName)).isEqualTo(1)
        assertThat(auditCount(adminId)).isZero()
    }

    @Test
    fun `같은 아이디로 파트너 계정을 동시에 만들면 매번 하나만 저장되고 나머지는 모두 00250(409)이며 회원·역할·회사 연결·감사 로그를 남기지 않는다`() {
        val rounds = List(ROUNDS) {
            val adminIds = saveMasters(CONCURRENCY)
            val agencyId = saveAgency(adminIds.first())
            val key = newKey()
            val requests = List(CONCURRENCY) { partnerRequest(loginId = key, email = "${key}_$it@example.com") }

            val outcomes = race { index -> partnerFacade.create(adminIds[index], agencyId, requests[index]) }

            val winner = requests.getOrNull(outcomes.indexOf(null))?.let { it.loginId to it.email }
            resultOf(outcomes, *partnerRows(key, winner, adminIds, agencyId))
        }

        assertThat(rounds).containsOnly(expectedRace("00250/409", *PARTNER_ROWS_ONE_SAVED))
    }

    @Test
    fun `같은 이메일로 파트너 계정을 동시에 만들면 매번 하나만 저장되고 나머지는 모두 00251(409)이며 회원·역할·회사 연결·감사 로그를 남기지 않는다`() {
        val rounds = List(ROUNDS) {
            val adminIds = saveMasters(CONCURRENCY)
            val agencyId = saveAgency(adminIds.first())
            val key = newKey()
            val requests = List(CONCURRENCY) { partnerRequest(loginId = "${key}_$it", email = "$key@example.com") }

            val outcomes = race { index -> partnerFacade.create(adminIds[index], agencyId, requests[index]) }

            val winner = requests.getOrNull(outcomes.indexOf(null))?.let { it.loginId to it.email }
            resultOf(outcomes, *partnerRows(key, winner, adminIds, agencyId))
        }

        assertThat(rounds).containsOnly(expectedRace("00251/409", *PARTNER_ROWS_ONE_SAVED))
    }

    @Test
    fun `같은 아이디나 이메일의 회원이 커밋되기 전에 파트너 계정을 만들면 그 커밋을 기다린 뒤 00250과 00251(409)이고 아무것도 남기지 않는다`() {
        val adminIds = saveMasters(1)
        val adminId = adminIds.single()
        val agencyId = saveAgency(adminId)
        val sameLoginId = newKey()
        val sameEmail = newKey()

        val byLoginId = whileUncommitted({ saveMember(sameLoginId, "${sameLoginId}_holder@example.com") }) {
            partnerFacade.create(adminId, agencyId, partnerRequest(sameLoginId, "$sameLoginId@example.com"))
        }
        val byEmail = whileUncommitted({ saveMember("${sameEmail}_holder", "$sameEmail@example.com") }) {
            partnerFacade.create(adminId, agencyId, partnerRequest(sameEmail, "$sameEmail@example.com"))
        }

        assertThat(listOf(byLoginId, byEmail)).containsExactly(Pending(true, "00250/409"), Pending(true, "00251/409"))
        assertThat(mapOf(*partnerRows(sameLoginId, sameLoginId to "$sameLoginId@example.com", adminIds, agencyId)))
            .isEqualTo(mapOf(*PARTNER_ROWS_ONLY_HOLDER))
        assertThat(mapOf(*partnerRows(sameEmail, sameEmail to "$sameEmail@example.com", adminIds, agencyId)))
            .isEqualTo(mapOf(*PARTNER_ROWS_ONLY_HOLDER))
    }

    @Test
    fun `같은 아이디로 관리자 계정을 동시에 등록하면 매번 하나만 저장되고 나머지는 모두 00250(409)이며 회원·역할·감사 로그를 남기지 않는다`() {
        val rounds = List(ROUNDS) {
            val adminIds = saveMasters(CONCURRENCY)
            val key = newKey()
            val requests = List(CONCURRENCY) { adminRequest(loginId = key, email = "${key}_$it@example.com") }

            val outcomes = race { index -> adminFacade.createAdminMember(adminIds[index], requests[index]) }

            val winner = requests.getOrNull(outcomes.indexOf(null))?.let { it.loginId to it.email }
            resultOf(outcomes, *memberRows(key, winner, adminIds, AuditAction.ADMIN_CREATE))
        }

        assertThat(rounds).containsOnly(expectedRace("00250/409", *ADMIN_ROWS_ONE_SAVED))
    }

    @Test
    fun `같은 이메일로 관리자 계정을 동시에 등록하면 매번 하나만 저장되고 나머지는 모두 00251(409)이며 회원·역할·감사 로그를 남기지 않는다`() {
        val rounds = List(ROUNDS) {
            val adminIds = saveMasters(CONCURRENCY)
            val key = newKey()
            val requests = List(CONCURRENCY) { adminRequest(loginId = "${key}_$it", email = "$key@example.com") }

            val outcomes = race { index -> adminFacade.createAdminMember(adminIds[index], requests[index]) }

            val winner = requests.getOrNull(outcomes.indexOf(null))?.let { it.loginId to it.email }
            resultOf(outcomes, *memberRows(key, winner, adminIds, AuditAction.ADMIN_CREATE))
        }

        assertThat(rounds).containsOnly(expectedRace("00251/409", *ADMIN_ROWS_ONE_SAVED))
    }

    @Test
    fun `같은 아이디나 이메일의 회원이 커밋되기 전에 관리자 계정을 등록하면 그 커밋을 기다린 뒤 00250과 00251(409)이고 아무것도 남기지 않는다`() {
        val adminIds = saveMasters(1)
        val adminId = adminIds.single()
        val sameLoginId = newKey()
        val sameEmail = newKey()

        val byLoginId = whileUncommitted({ saveMember(sameLoginId, "${sameLoginId}_holder@example.com") }) {
            adminFacade.createAdminMember(adminId, adminRequest(sameLoginId, "$sameLoginId@example.com"))
        }
        val byEmail = whileUncommitted({ saveMember("${sameEmail}_holder", "$sameEmail@example.com") }) {
            adminFacade.createAdminMember(adminId, adminRequest(sameEmail, "$sameEmail@example.com"))
        }

        assertThat(listOf(byLoginId, byEmail)).containsExactly(Pending(true, "00250/409"), Pending(true, "00251/409"))
        assertThat(mapOf(*memberRows(sameLoginId, sameLoginId to "$sameLoginId@example.com", adminIds, AuditAction.ADMIN_CREATE)))
            .isEqualTo(mapOf(*ADMIN_ROWS_ONLY_HOLDER))
        assertThat(mapOf(*memberRows(sameEmail, sameEmail to "$sameEmail@example.com", adminIds, AuditAction.ADMIN_CREATE)))
            .isEqualTo(mapOf(*ADMIN_ROWS_ONLY_HOLDER))
    }

    /** 한 번의 동시 등록 결과: 받아들여진 요청 수, 정렬한 거절 결과, 확인한 행 수 */
    private data class RaceResult(
        val accepted: Int,
        val rejections: List<String>,
        val rows: Map<String, Int>,
    )

    /** 먼저 넣은 쪽이 커밋하기 전에 보낸 요청이 그 행을 기다렸는지와 그 요청의 결과 */
    private data class Pending(
        val waited: Boolean,
        val outcome: String?,
    )

    private fun resultOf(outcomes: List<String?>, vararg rows: Pair<String, Int>) =
        RaceResult(outcomes.count { it == null }, outcomes.filterNotNull().sorted(), mapOf(*rows))

    private fun expectedRace(rejection: String, vararg rows: Pair<String, Int>) = RaceResult(
        1,
        List(CONCURRENCY - 1) {
            rejection
        },
        mapOf(*rows),
    )

    /** CONCURRENCY개 요청을 모두 준비시킨 뒤 한꺼번에 출발시키고, 요청 순서대로 결과를 돌려준다 */
    private fun race(request: (Int) -> Unit): List<String?> {
        val ready = CountDownLatch(CONCURRENCY)
        val start = CountDownLatch(1)

        return Executors.newFixedThreadPool(CONCURRENCY).use { pool ->
            val futures = List(CONCURRENCY) { index ->
                pool.submit(
                    Callable {
                        ready.countDown()
                        start.await()
                        outcomeOf { request(index) }
                    },
                )
            }
            assertThat(ready.await(30, TimeUnit.SECONDS)).describedAs("요청 준비").isTrue()
            start.countDown()
            futures.map { it.get(60, TimeUnit.SECONDS) }
        }
    }

    /** 다른 트랜잭션이 [hold]로 같은 값을 넣고 커밋하지 않은 동안 [request]를 보낸다. 요청이 그 행을 기다리는 것을 본 뒤 커밋한다 */
    private fun whileUncommitted(hold: () -> Unit, request: () -> Unit): Pending {
        val held = CountDownLatch(1)
        val release = CountDownLatch(1)

        return Executors.newFixedThreadPool(2).use { pool ->
            val holder = pool.submit(
                Callable {
                    transaction(db) {
                        hold()
                        flushCache()
                        held.countDown()
                        release.await(30, TimeUnit.SECONDS)
                    }
                },
            )

            try {
                assertThat(held.await(30, TimeUnit.SECONDS)).describedAs("먼저 넣은 행").isTrue()
                val follower = pool.submit(Callable { outcomeOf(request) })
                val waited = awaitLockWait(follower)
                release.countDown()
                assertThat(holder.get(30, TimeUnit.SECONDS)).describedAs("먼저 넣은 쪽의 커밋").isTrue()
                Pending(waited, follower.get(30, TimeUnit.SECONDS))
            } finally {
                release.countDown()
            }
        }
    }

    /** 요청이 끝나기 전에 행 잠금을 기다리는 연결이 보이면 true. 요청이 먼저 끝나거나 10초 안에 보이지 않으면 false */
    private fun awaitLockWait(request: Future<*>): Boolean {
        val deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos()

        while (System.nanoTime() < deadline) {
            if (count("SELECT count(*) FROM pg_stat_activity WHERE wait_event_type = 'Lock' AND datname = current_database()") > 0) return true
            if (isDoneWithin(request, 50)) return false
        }

        return false
    }

    private fun isDoneWithin(task: Future<*>, millis: Long): Boolean =
        try {
            task.get(millis, TimeUnit.MILLISECONDS)
            true
        } catch (_: TimeoutException) {
            false
        }

    /** 성공하면 null, 업무 예외면 "코드/HTTP 상태", 그 밖의 예외면 예외 이름과 SQLSTATE */
    private fun outcomeOf(request: () -> Unit): String? = runCatching(request).exceptionOrNull()?.let { failure ->
        (failure as? BusinessException)?.let { "${it.result.code}/${it.httpStatus.value()}" }
            ?: "${failure.javaClass.simpleName}(${generateSequence(failure) {
                it.cause
            }.filterIsInstance<SQLException>().firstOrNull()?.sqlState})"
    }

    /** key로 시작하는 아이디나 이메일의 회원, 그 역할 연결, 요청한 관리자들의 감사 로그와 저장된 회원을 가리키는 감사 로그의 수 */
    private fun memberRows(
        key: String,
        winner: Pair<String, String>?,
        adminIds: List<UUID>,
        action: String,
    ): Array<Pair<String, Int>> = arrayOf(
        "회원" to count("SELECT count(*) FROM auth.member m WHERE $OF_KEY", "$key%", "$key%"),
        "요청한 회원" to (winner?.let { count("SELECT count(*) FROM auth.member WHERE login_id = ? AND email = ?", it.first, it.second) } ?: 0),
        "역할 연결" to count("SELECT count(*) FROM auth.member_role r JOIN auth.member m ON m.id = r.member_id WHERE $OF_KEY", "$key%", "$key%"),
        "감사 로그" to adminIds.sumOf { auditCount(it) },
        "저장된 회원의 감사 로그" to adminIds.sumOf {
            count(
                "SELECT count(*) FROM audit.audit_log a JOIN auth.member m ON a.target_id = m.id::text WHERE a.actor_id = ? AND a.action = ? AND $OF_KEY",
                it.toString(),
                action,
                "$key%",
                "$key%",
            )
        },
    )

    private fun partnerRows(
        key: String,
        winner: Pair<String, String>?,
        adminIds: List<UUID>,
        agencyId: UUID,
    ): Array<Pair<String, Int>> =
        memberRows(key, winner, adminIds, AuditAction.PARTNER_ACCOUNT_CREATE) +
            ("회사 연결" to count("SELECT count(*) FROM auth.sales_agency_member WHERE agency_id = ?", agencyId))

    private fun auditCount(adminId: UUID): Int = count("SELECT count(*) FROM audit.audit_log WHERE actor_id = ?", adminId.toString())

    private fun auditCount(
        adminId: UUID,
        action: String,
        targetId: UUID?,
    ): Int = targetId?.let {
        count(
            "SELECT count(*) FROM audit.audit_log WHERE actor_id = ? AND action = ? AND target_id = ?",
            adminId.toString(),
            action,
            it.toString(),
        )
    } ?: 0

    private fun count(sql: String, vararg params: Any): Int =
        DriverManager.getConnection(database.url, database.user, database.password).use { connection ->
            connection.prepareStatement(sql).use { statement ->
                params.forEachIndexed { index, param -> statement.setObject(index + 1, param) }
                statement.executeQuery().use { rows ->
                    rows.next()
                    rows.getInt(1)
                }
            }
        }

    private fun saveAgency(adminId: UUID): UUID = transaction(db) { SalesAgencyEntity.create("테스트파트너-${UUID.randomUUID()}", adminId).id.value }

    /** 계정 생성은 요청자 행을 잠그므로, 등록끼리 겹치게 하려면 요청마다 다른 관리자를 쓴다 */
    private fun saveMasters(count: Int): List<UUID> = transaction(db) { List(count) { saveActiveMaster() } }

    private fun saveMember(loginId: String, email: String) {
        MemberEntity.createAdmin(loginId, "encoded", email, "01012345678", "테스트직원")
    }

    private fun partnerRequest(loginId: String, email: String) = CreatePartnerAccountRequest(loginId, PASSWORD, email, "01012345678", "테스트직원")

    private fun adminRequest(loginId: String, email: String) =
        CreateAdminMemberRequest(loginId, PASSWORD, email, "01012345678", MemberType.ADMIN_USER, "테스트직원")

    private fun newKey(): String = "dup" + UUID.randomUUID().toString().replace("-", "").take(12)

    private fun newZoneName(): String = "구역-${UUID.randomUUID()}"

    private companion object {

        const val ROUNDS = 10
        const val CONCURRENCY = 8
        const val PASSWORD = "Test1234!"
        const val OF_KEY = "(m.login_id LIKE ? OR m.email LIKE ?)"

        val ADMIN_ROWS_ONE_SAVED = arrayOf("회원" to 1, "요청한 회원" to 1, "역할 연결" to 1, "감사 로그" to 1, "저장된 회원의 감사 로그" to 1)
        val PARTNER_ROWS_ONE_SAVED = ADMIN_ROWS_ONE_SAVED + ("회사 연결" to 1)
        val ADMIN_ROWS_ONLY_HOLDER = arrayOf("회원" to 1, "요청한 회원" to 0, "역할 연결" to 0, "감사 로그" to 0, "저장된 회원의 감사 로그" to 0)
        val PARTNER_ROWS_ONLY_HOLDER = ADMIN_ROWS_ONLY_HOLDER + ("회사 연결" to 0)
    }
}
