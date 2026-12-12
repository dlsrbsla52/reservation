package com.media.bus.iam.sales.service

import com.media.bus.common.exceptions.BusinessException
import com.media.bus.contract.entity.member.MemberType
import com.media.bus.iam.auth.entity.MemberRoleEntity
import com.media.bus.iam.auth.entity.RoleEntity
import com.media.bus.iam.auth.entity.RoleTable
import com.media.bus.iam.auth.result.AuthResult
import com.media.bus.iam.member.entity.MemberEntity
import com.media.bus.iam.port.dto.stop.RegionInfo
import com.media.bus.iam.sales.commissionPolicyQueryService
import com.media.bus.iam.sales.commissionRateService
import com.media.bus.iam.sales.dto.*
import com.media.bus.iam.sales.entity.SalesAgencyEntity
import com.media.bus.iam.sales.entity.enums.SalesAgencyStatus
import com.media.bus.iam.sales.entity.enums.SellerType
import com.media.bus.iam.sales.regionPortOf
import com.media.bus.iam.sales.repository.*
import com.media.bus.iam.sales.sellerTypeService
import liquibase.Liquibase
import liquibase.database.DatabaseFactory
import liquibase.database.jvm.JdbcConnection
import liquibase.resource.ClassLoaderResourceAccessor
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.jetbrains.exposed.v1.core.DatabaseConfig
import org.jetbrains.exposed.v1.core.SqlLogger
import org.jetbrains.exposed.v1.core.Transaction
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.statements.StatementContext
import org.jetbrains.exposed.v1.dao.flushCache
import org.jetbrains.exposed.v1.exceptions.ExposedSQLException
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable
import java.math.BigDecimal
import java.sql.DriverManager
import java.sql.SQLException
import java.time.Duration
import java.time.LocalDate
import java.util.*
import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.random.Random

/** iam changelog와 판매자·요율 제약·잠금을 실제 PostgreSQL로 확인한다(기본 비활성). 실패를 재시도로 가리지 않도록 트랜잭션을 한 번만 시도한다 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@EnabledIfEnvironmentVariable(named = "IAM_IT_JDBC_URL", matches = ".+")
@DisplayName("판매자·요율 PostgreSQL 검증")
class SalesCommissionPostgresIT {

    private lateinit var db: Database
    private lateinit var url: String
    private val user = System.getenv("IAM_IT_DB_USER") ?: "postgres"
    private val password = System.getenv("IAM_IT_DB_PASSWORD") ?: "it"
    private val adminId = UUID.randomUUID()
    private val calendar = SalesCalendar()
    private val today = calendar.today()

    private val sellerTypeService = sellerTypeService(calendar)
    private val rateService = commissionRateService(calendar)
    private val agencyService = SalesAgencyService(SalesAgencyRepository())
    private val queryService = commissionPolicyQueryService()

    @BeforeAll
    fun setUp() {
        url = System.getenv("IAM_IT_JDBC_URL")
        DriverManager.getConnection(url, user, password).use { connection ->
            val database = DatabaseFactory.getInstance().findCorrectDatabaseImplementation(JdbcConnection(connection))
            Liquibase("db/changelog/iam/db.changelog-master.xml", ClassLoaderResourceAccessor(), database).update("")
        }
        db = Database.connect(
            url = url,
            driver = "org.postgresql.Driver",
            user = user,
            password = password,
            databaseConfig = DatabaseConfig { defaultMaxAttempts = 1 },
        )
    }

    @Test
    fun `iam changelog가 판매자와 요율 테이블과 제약을 만든다`() {
        val tables = query(
            "SELECT table_name FROM information_schema.tables WHERE table_schema = 'auth' AND table_name IN " +
                "('sales_agency','seller_type_period','commission_rate_table','commission_premium_district_version'," +
                "'commission_premium_district','sales_agency_rate')",
        )
        val constraints = query(
            "SELECT conname FROM pg_constraint WHERE conname IN ('ck_seller_type_period_range','uq_seller_type_period_member_from'," +
                "'fk_seller_type_period_member','fk_seller_type_period_closed_period','ck_commission_rate_table_fields'," +
                "'ck_commission_rate_table_rates','ck_commission_rate_table_revision','uq_commission_rate_table_type_from_revision'," +
                "'uq_commission_premium_district_version_from_revision','ck_commission_premium_district_version_revision'," +
                "'ck_sales_agency_rate_range','ck_sales_agency_rate_revision','uq_sales_agency_rate_agency_from_revision'," +
                "'fk_sales_agency_rate_agency','uq_commission_premium_district_version_district','uq_sales_agency_name')",
        )

        assertThat(tables).hasSize(6)
        assertThat(constraints).hasSize(16)
    }

    @Test
    fun `요율표 유형별 필수 칸과 요율 범위는 DB도 거절한다`() {
        val insert = "INSERT INTO auth.commission_rate_table (id, seller_type, effective_from, revision, base_rate, premium_rate, " +
            "low_tier_count, low_tier_rate, premium_counts_toward_tier, created_by) VALUES (gen_random_uuid(), "
        val from = "CURRENT_DATE + ${40_000 + Random.nextInt(10_000)}"

        listOf(
            "'SALARIED', $from, 1, 1.11, 2.22, NULL, NULL, NULL, gen_random_uuid())",
            "'INCENTIVE', $from, 1, 1.11, 2.22, 2, 0.5, false, gen_random_uuid())",
            "'INCENTIVE', $from, 1, 100.01, 2.22, NULL, NULL, NULL, gen_random_uuid())",
            "'INCENTIVE', $from, 0, 1.11, 2.22, NULL, NULL, NULL, gen_random_uuid())",
        ).forEach { values ->
            assertThatThrownBy {
                execute(insert + values)
            }.isInstanceOf(SQLException::class.java).hasMessageContaining("ck_commission_rate_table")
        }
        execute(insert + "'SALARIED', $from, 1, 1.11, 2.22, 2, 0.5, false, gen_random_uuid())")
        assertThatThrownBy { execute(insert + "'SALARIED', $from, 1, 1.11, 2.22, 2, 0.5, false, gen_random_uuid())") }
            .isInstanceOf(SQLException::class.java).hasMessageContaining("uq_commission_rate_table_type_from_revision")
    }

    @Test
    fun `판매자 유형 기간을 동시에 넣어도 회원 행 잠금으로 기간이 겹치지 않는다`() {
        val memberId = saveAdmin()
        val dates = (1L..8L).map { today.plusDays(it) }.shuffled()
        val ready = CountDownLatch(dates.size)
        val executor = Executors.newVirtualThreadPerTaskExecutor()

        val outcomes = executor.use { pool ->
            dates.map { from ->
                pool.submit(
                    Callable {
                        ready.countDown()
                        ready.await()
                        runCatching {
                            transaction(db) {
                                sellerTypeService.addPeriod(
                                    memberId,
                                    CreateSellerTypePeriodRequest(SellerType.INCENTIVE, from, null, null),
                                    adminId,
                                )
                            }
                        }.exceptionOrNull()
                    },
                )
            }.map { it.get() }
        }

        val periods = transaction(db) { SellerTypePeriodRepository().findAllByMemberId(memberId).map { it.effectiveFrom to it.effectiveTo } }
        assertThat(outcomes.filterNotNull()).allMatch { it is BusinessException && it.result == AuthResult.SELLER_TYPE_PERIOD_OVERLAP }
        assertThat(periods).isNotEmpty
        periods.zipWithNext().forEach { (previous, next) -> assertThat(previous.second).isEqualTo(next.first.minusDays(1)) }
        assertThat(periods.last().second).isNull()
    }

    @Test
    fun `요율표 시작일 전날에는 이전 판을 당일에는 새 판을 고른다`() {
        val base = today.plusDays(50_000)
        val first = transaction(db) { rateService.createRateTable(incentive(base, "1.11"), adminId) }.after
        val second = transaction(db) { rateService.createRateTable(incentive(base.plusDays(1), "2.22"), adminId) }.after

        assertThat(transaction(db) { queryService.rateTablesOn(base) }.incentive?.id).isEqualTo(first.id)
        assertThat(transaction(db) { queryService.rateTablesOn(base.plusDays(1)) }.incentive?.id).isEqualTo(second.id)
    }

    @Test
    fun `대행사 이름이 검사 뒤 저장 전에 먼저 저장되면 등록과 수정 모두 500이 아니라 A0036이다`() {
        val renamed = transaction(db) { agencyService.create("대행사-${UUID.randomUUID()}", adminId) }

        val created = raceWithUncommittedAgency { name -> agencyService.create(name, adminId) }
        val updated = raceWithUncommittedAgency { name -> agencyService.update(renamed.id, name, SalesAgencyStatus.ACTIVE, adminId) }

        listOf(created, updated).forEach { (outcome, blocked) ->
            assertThat(blocked).describedAs("먼저 저장한 트랜잭션을 기다렸는지").isTrue()
            assertThat(outcome).isInstanceOf(BusinessException::class.java)
            assertThat((outcome as BusinessException).result).isEqualTo(AuthResult.SALES_AGENCY_NAME_DUPLICATED)
        }
    }

    @Test
    fun `같은 유형과 시작일의 요율표를 동시에 등록해도 등록 순번이 겹치지 않고 변경 전 값은 바로 앞 등록이다`() {
        val date = today.plusDays(60_000L + Random.nextLong(10_000))
        val count = 8
        val ready = CountDownLatch(count)

        val changes = Executors.newVirtualThreadPerTaskExecutor().use { pool ->
            (1..count).map { n ->
                pool.submit(
                    Callable {
                        ready.countDown()
                        ready.await()
                        transaction(db) { rateService.createRateTable(incentive(date, "1.0$n"), adminId) }
                    },
                )
            }.map { it.get() }
        }.sortedBy { it.after.revision }

        assertThat(changes.map { it.after.revision }).containsExactlyElementsOf(1..count)
        assertThat(changes.first().before?.effectiveFrom).isNotEqualTo(date)
        changes.zipWithNext().forEach { (previous, next) -> assertThat(next.before?.id).isEqualTo(previous.after.id) }
        assertThat(transaction(db) { queryService.rateTablesOn(date) }.incentive?.id).isEqualTo(changes.last().after.id)
    }

    @Test
    fun `같은 시작일 요율표는 등록 시각이 같고 ID가 작아도 등록 순번이 큰 판을 고른다`() {
        val date = today.plusDays(80_000L + Random.nextLong(10_000))
        val (smaller, larger) = listOf(UUID.randomUUID(), UUID.randomUUID()).sortedWith { a, b -> a.toString().compareTo(b.toString()) }
        listOf(smaller to 2, larger to 1).forEach { (id, revision) ->
            execute(
                "INSERT INTO auth.commission_rate_table " +
                    "(id, seller_type, effective_from, revision, base_rate, premium_rate, created_by, created_at) " +
                    "VALUES ('$id', 'INCENTIVE', DATE '$date', $revision, 1.11, 2.22, gen_random_uuid(), TIMESTAMPTZ '2030-01-01 00:00:00+09')",
            )
        }

        assertThat(transaction(db) { queryService.rateTablesOn(date) }.incentive?.id).isEqualTo(smaller)
    }

    @Test
    fun `묶음 등록 중 급여형 요율표가 DB 제약에 걸리면 먼저 들어간 인센티브형 요율표와 할증 자치구 판도 남지 않는다`() {
        val date = today.plusDays(90_000L + Random.nextLong(10_000))
        val outOfRange = salariedValues().copy(baseRate = BigDecimal("100.01"))
        val insertedRateTables = mutableListOf<String>()

        val failure = runCatching {
            transaction(db) {
                addLogger(
                    object : SqlLogger {
                        override fun log(context: StatementContext, transaction: Transaction) {
                            val sql = context.sql(transaction)
                            if (sql.startsWith("INSERT") && sql.contains("commission_rate_table")) insertedRateTables += sql
                        }
                    },
                )
                rateService.createPolicyVersions(
                    CreateCommissionPolicyVersionsRequest(
                        date,
                        null,
                        incentiveValues(),
                        outOfRange,
                        listOf(PremiumDistrictItem("SIDO-A", "GU-1")),
                    ),
                    adminId,
                )
            }
        }.exceptionOrNull()

        assertThat(failure).isInstanceOf(ExposedSQLException::class.java).hasMessageContaining("ck_commission_rate_table")
        assertThat(insertedRateTables).describedAs("실패 전에 DB에 들어간 요율표").isNotEmpty()
        assertThat(query("SELECT id FROM auth.commission_rate_table WHERE effective_from = DATE '$date'")).isEmpty()
        assertThat(query("SELECT id FROM auth.commission_premium_district_version WHERE effective_from = DATE '$date'")).isEmpty()
    }

    @Test
    fun `같은 시작일 묶음 두 건을 동시에 등록하면 한 건씩 차례로 쌓여 교착 없이 판마다 등록 순번이 1과 2가 된다`() {
        val date = today.plusDays(100_000L + Random.nextLong(10_000))
        val ready = CountDownLatch(2)
        val request =
            CreateCommissionPolicyVersionsRequest(date, null, incentiveValues(), salariedValues(), listOf(PremiumDistrictItem("SIDO-A", "GU-1")))

        val (first, second) = Executors.newVirtualThreadPerTaskExecutor().use { pool ->
            (1..2).map {
                pool.submit(
                    Callable {
                        ready.countDown()
                        ready.await()
                        transaction(db) { rateService.createPolicyVersions(request, adminId) }
                    },
                )
            }.map { it.get(30, TimeUnit.SECONDS) }
        }.sortedBy { it.incentive?.after?.revision }

        assertThat(revisions(first)).containsExactly(1, 1, 1)
        assertThat(revisions(second)).containsExactly(2, 2, 2)
        assertThat(listOf(second.incentive?.before?.id, second.salaried?.before?.id, second.premiumDistricts?.before?.id))
            .containsExactly(first.incentive?.after?.id, first.salaried?.after?.id, first.premiumDistricts?.after?.id)
        val effective = transaction(db) { queryService.rateTablesOn(date) }
        assertThat(listOf(effective.incentive?.id, effective.salaried?.id, effective.premiumDistricts?.id))
            .containsExactly(second.incentive?.after?.id, second.salaried?.after?.id, second.premiumDistricts?.after?.id)
    }

    @Test
    fun `할증 자치구가 지역 기준 데이터와 맞지 않으면 A0048로 거절하고 묶음의 요율표도 남기지 않는다`() {
        val date = today.plusDays(110_000L + Random.nextLong(10_000))
        val regions = listOf(
            RegionInfo("11", "서울특별시", RegionInfo.SIDO, null, true),
            RegionInfo("41", "경기도", RegionInfo.SIDO, null, true),
            RegionInfo("11110", "종로구", RegionInfo.SIGUNGU, "11", true),
        )
        val service = commissionRateService(calendar, regionPortOf(regions))

        listOf(PremiumDistrictItem("11", "11999"), PremiumDistrictItem("41", "11110")).forEach { district ->
            val failure = runCatching {
                transaction(db) {
                    service.createPolicyVersions(
                        CreateCommissionPolicyVersionsRequest(date, null, incentiveValues(), salariedValues(), listOf(district)),
                        adminId,
                    )
                }
            }.exceptionOrNull()
            assertThat((failure as? BusinessException)?.result).isEqualTo(AuthResult.PREMIUM_DISTRICT_REGION_INVALID)
        }
        assertThat(query("SELECT id FROM auth.commission_rate_table WHERE effective_from = DATE '$date'")).isEmpty()
        assertThat(query("SELECT id FROM auth.commission_premium_district_version WHERE effective_from = DATE '$date'")).isEmpty()
        val accepted = transaction(db) {
            service.createPremiumDistrictVersion(
                CreatePremiumDistrictVersionRequest(date, listOf(PremiumDistrictItem("11", "11110")), null),
                adminId,
            )
        }
        assertThat(accepted.after.districts).containsExactly(PremiumDistrictItem("11", "11110"))
    }

    private fun revisions(change: CommissionPolicyVersionsChange): List<Int?> =
        listOf(change.incentive?.after?.revision, change.salaried?.after?.revision, change.premiumDistricts?.after?.revision)

    private fun incentiveValues() = CommissionRateTableValues(BigDecimal("1.11"), BigDecimal("2.22"), null, null, null)

    private fun salariedValues() = CommissionRateTableValues(BigDecimal("1.11"), BigDecimal("2.22"), 2, BigDecimal("0.50"), false)

    /** 다른 트랜잭션이 같은 이름의 대행사를 넣고 커밋하지 않은 동안 action을 실행한다. action의 예외와, 먼저 저장한 쪽이 action의 대기를 본 뒤 커밋했는지를 돌려준다 */
    private fun raceWithUncommittedAgency(action: (String) -> Any): Pair<Throwable?, Boolean> {
        val name = "대행사-${UUID.randomUUID()}"
        val inserted = CountDownLatch(1)

        return Executors.newVirtualThreadPerTaskExecutor().use { pool ->
            val holder = pool.submit(
                Callable {
                    transaction(db) {
                        SalesAgencyEntity.create(name, adminId)
                        flushCache()
                        inserted.countDown()
                        awaitLockWaiter("sales_agency")
                    }
                },
            )
            inserted.await()
            val outcome = runCatching { transaction(db) { action(name) } }.exceptionOrNull()
            outcome to holder.get()
        }
    }

    private fun awaitLockWaiter(table: String): Boolean {
        val deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos()

        while (System.nanoTime() < deadline) {
            val waiting = query("SELECT pid FROM pg_stat_activity WHERE wait_event_type = 'Lock' AND query LIKE '%$table%'")
            if (waiting.isNotEmpty()) return true
            Thread.sleep(20)
        }

        return false
    }

    private fun incentive(from: LocalDate, baseRate: String) = CreateCommissionRateTableRequest(
        SellerType.INCENTIVE,
        from,
        BigDecimal(baseRate),
        BigDecimal("2.22"),
        null,
        null,
        null,
        null,
    )

    private fun saveAdmin(): UUID = transaction(db) {
        val loginId = "it_${UUID.randomUUID().toString().take(8)}"
        val member = MemberEntity.createAdmin(loginId, "encoded", "$loginId@example.com", "01012345678", "판매자")
        MemberRoleEntity.create(member, RoleEntity.find { RoleTable.name eq MemberType.ADMIN_USER.name }.single())
        member.id.value
    }

    private fun query(sql: String): List<String> = DriverManager.getConnection(url, user, password).use { connection ->
        connection.createStatement().use { statement ->
            statement.executeQuery(sql).use { rows -> generateSequence { if (rows.next()) rows.getString(1) else null }.toList() }
        }
    }

    private fun execute(sql: String) = DriverManager.getConnection(url, user, password).use { connection ->
        connection.createStatement().use { it.execute(sql) }
    }
}
