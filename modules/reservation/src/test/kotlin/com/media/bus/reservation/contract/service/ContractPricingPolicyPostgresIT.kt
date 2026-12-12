package com.media.bus.reservation.contract.service

import com.media.bus.common.exceptions.BusinessException
import com.media.bus.common.exceptions.ServiceException
import com.media.bus.common.result.type.CommonResult
import com.media.bus.reservation.contract.dto.response.ContractPricingPolicyView
import com.media.bus.reservation.contract.entity.ContractPricingDiscountTierTable
import com.media.bus.reservation.contract.entity.ContractPricingPlanRuleTable
import com.media.bus.reservation.contract.entity.ContractPricingPolicyTable
import com.media.bus.reservation.contract.pricing.*
import com.media.bus.reservation.contract.repository.ContractPricingPolicyRepository
import com.media.bus.reservation.contract.result.ContractResult
import liquibase.Liquibase
import liquibase.database.DatabaseFactory
import liquibase.database.jvm.JdbcConnection
import liquibase.resource.ClassLoaderResourceAccessor
import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.deleteAll
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.junit.jupiter.api.*
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable
import java.math.BigDecimal
import java.sql.DriverManager
import java.time.LocalDate
import java.util.*
import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** 판매 조건 판의 저장·적용 시작일 조회·삭제·DB 제약을 실제 PostgreSQL로 확인한다(기본 비활성). 금액·비율·보너스 개월은 더미다 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@EnabledIfEnvironmentVariable(named = "RESERVATION_IT_JDBC_URL", matches = ".+")
@DisplayName("판매 조건 판 PostgreSQL 검증")
class ContractPricingPolicyPostgresIT {

    private lateinit var db: Database
    private val service = ContractPricingPolicyService(ContractPricingPolicyRepository())
    private val adminId = UUID.randomUUID()
    private val today = LocalDate.parse("2027-01-01")

    private val rule = PricingRule(
        planTerms = mapOf(
            PaymentPlan.MONTHLY to PlanTerms(3, listOf(tier(1, "0"), tier(3, "3"), tier(5, "11"))),
            PaymentPlan.LUMP_SUM to PlanTerms(5, listOf(tier(1, "1.5"), tier(5, "7.25"))),
        ),
        shortTermSurchargeMonthly = BigDecimal("12345"),
        shortTermMaxMonths = 5,
        benefitMinMonths = 12,
        benefitMaxMonths = 12,
        freeDesignChangesPerYear = 3,
        terminationNoticeDays = 17,
        billingMonthsAfterTermination = 2,
    )

    @BeforeAll
    fun setUp() {
        val url = System.getenv("RESERVATION_IT_JDBC_URL")
        val user = System.getenv("RESERVATION_IT_DB_USER") ?: "postgres"
        val password = System.getenv("RESERVATION_IT_DB_PASSWORD") ?: "it"
        DriverManager.getConnection(url, user, password).use { connection ->
            val database = DatabaseFactory.getInstance().findCorrectDatabaseImplementation(JdbcConnection(connection))
            Liquibase("db/changelog/reservation/db.changelog-master.xml", ClassLoaderResourceAccessor(), database).update("")
        }
        db = Database.connect(url = url, driver = "org.postgresql.Driver", user = user, password = password)
    }

    @BeforeEach
    fun clean() {
        transaction(db) {
            ContractPricingDiscountTierTable.deleteAll()
            ContractPricingPlanRuleTable.deleteAll()
            ContractPricingPolicyTable.deleteAll()
        }
    }

    private fun create(
        effectiveFrom: LocalDate,
        rule: PricingRule = this.rule,
        today: LocalDate = effectiveFrom.minusDays(1),
    ) =
        transaction(db) { service.create(effectiveFrom, rule, adminId, today) }

    @Test
    fun `판이 하나도 없으면 409 다`() {
        val ex = assertThrows<BusinessException> { transaction(db) { service.findRuleEffectiveOn(today) } }

        assertThat(ex.result).isEqualTo(ContractResult.PRICING_POLICY_NOT_EFFECTIVE)
    }

    @Test
    fun `기준일 이하인 가장 늦은 적용 시작일의 판을 쓴다`() {
        val first = create(LocalDate.parse("2027-01-01"))
        val second = create(LocalDate.parse("2027-03-01"), rule.copy(terminationNoticeDays = 29))

        fun effectiveOn(date: String) = transaction(db) { service.findRuleEffectiveOn(LocalDate.parse(date)) }

        assertThrows<BusinessException> { effectiveOn("2026-12-31") }
        assertThat(effectiveOn("2027-01-01").policyId).isEqualTo(first.id)
        assertThat(effectiveOn("2027-02-28").policyId).isEqualTo(first.id)
        assertThat(effectiveOn("2027-03-01").policyId).isEqualTo(second.id)
        assertThat(effectiveOn("2027-03-01").rule.terminationNoticeDays).isEqualTo(29)
    }

    @Test
    fun `저장한 조건을 그대로 읽는다`() {
        create(today)

        val loaded = transaction(db) { service.findRuleEffectiveOn(today) }.rule

        assertThat(loaded.termsOf(PaymentPlan.MONTHLY).discountTiers.map { it.minPaidStops }).containsExactly(1, 3, 5)
        assertThat(loaded.termsOf(PaymentPlan.LUMP_SUM).discountRateFor(5)).isEqualTo(BigDecimal("7.25"))
        assertThat(loaded.termsOf(PaymentPlan.LUMP_SUM).bonusMonths).isEqualTo(5)
        assertThat(loaded.shortTermSurchargeMonthly).isEqualTo(BigDecimal("12345.00"))
        assertThat(loaded.billingMonthsAfterTermination).isEqualTo(2)
    }

    @Test
    fun `같은 적용 시작일은 다시 등록하지 못한다`() {
        create(today)

        val ex = assertThrows<BusinessException> { create(today) }

        assertThat(ex.result).isEqualTo(ContractResult.PRICING_POLICY_DUPLICATE_EFFECTIVE_FROM)
    }

    @Test
    fun `같은 적용 시작일을 동시에 등록하면 한 건만 저장되고 나머지는 유니크 제약에서 409 다`() {
        val inserted = CountDownLatch(1)
        val release = CountDownLatch(1)
        val pool = Executors.newFixedThreadPool(2)

        try {
            val first = pool.submit(
                Callable {
                    runCatching {
                        transaction(db) {
                            service.create(today, rule, adminId, today.minusDays(1)).also {
                                inserted.countDown()
                                release.await(10, TimeUnit.SECONDS)
                            }
                        }
                    }
                },
            )
            assertThat(inserted.await(10, TimeUnit.SECONDS)).isTrue()
            val second = pool.submit(Callable { runCatching { create(today) } })
            awaitLockWait()
            release.countDown()

            val firstResult: Result<ContractPricingPolicyView> = first.get(10, TimeUnit.SECONDS)
            val secondResult: Result<ContractPricingPolicyView> = second.get(10, TimeUnit.SECONDS)

            assertThat(firstResult.isSuccess).isTrue()
            assertThat((secondResult.exceptionOrNull() as BusinessException).result)
                .isEqualTo(ContractResult.PRICING_POLICY_DUPLICATE_EFFECTIVE_FROM)
            assertThat(transaction(db) { ContractPricingPolicyTable.selectAll().count() }).isEqualTo(1)
        } finally {
            release.countDown()
            pool.shutdownNow()
        }
    }

    @Test
    fun `목록은 늦은 순이고 오늘 적용되는 판 하나만 현재 판이다`() {
        create(today.minusDays(30))
        create(today)
        create(today.plusDays(1))

        val states = transaction(db) { service.findAll(today) }.map { it.effectiveFrom to it.state }

        assertThat(states).containsExactly(
            today.plusDays(1) to PricingPolicyState.SCHEDULED,
            today to PricingPolicyState.CURRENT,
            today.minusDays(30) to PricingPolicyState.SUPERSEDED,
        )
    }

    @Test
    fun `적용 예정 판은 보너스와 할인 구간까지 지우고 적용된 판은 남긴다`() {
        val current = create(today)
        val scheduled = create(today.plusDays(1))

        val ex = assertThrows<BusinessException> { transaction(db) { service.delete(current.id) { today } } }
        transaction(db) { service.delete(scheduled.id) { today } }

        assertThat(ex.result).isEqualTo(ContractResult.PRICING_POLICY_ALREADY_EFFECTIVE)
        transaction(db) {
            assertThat(ContractPricingPolicyTable.selectAll().map { it[ContractPricingPolicyTable.id].value }).containsExactly(current.id)
            assertThat(ContractPricingPlanRuleTable.selectAll().map { it[ContractPricingPlanRuleTable.policyId].value }.toSet())
                .containsExactly(current.id)
            assertThat(ContractPricingDiscountTierTable.selectAll().map { it[ContractPricingDiscountTierTable.policyId].value }.toSet())
                .containsExactly(current.id)
        }
    }

    @Test
    fun `코드 검증 범위 밖의 판매 조건 행은 DB가 넣지 않는다`() {
        val violations = listOf(
            mapOf("termination_notice_days" to "366"),
            mapOf("billing_months_after_termination" to "13"),
            mapOf("free_design_changes_per_year" to "101"),
            mapOf("short_term_surcharge_monthly" to "12345.5"),
            mapOf("short_term_surcharge_monthly" to "0", "short_term_max_months" to "121"),
            mapOf("benefit_max_months" to "121"),
        )

        violations.forEach { overrides ->
            assertThat(insertPolicyFails(overrides)).describedAs(overrides.toString()).contains("ck_contract_pricing_policy_values")
        }
        assertThat(insertPolicyFails(mapOf("benefit_min_months" to "13", "benefit_max_months" to "12")))
            .contains("ck_contract_pricing_policy_values")
        assertThat(insertPolicyFails(mapOf("short_term_max_months" to "12", "benefit_min_months" to "12")))
            .contains("ck_contract_pricing_policy_surcharge_before_benefit")
        assertThat(insertPolicyFails(mapOf("short_term_surcharge_monthly" to "0", "short_term_max_months" to "12"))).isNull()
    }

    @Test
    fun `범위 밖의 보너스 개월과 할인 구간 행은 DB가 넣지 않는다`() {
        val policyId = create(today).id

        fun fails(sql: String): String? = runCatching { transaction(db) { exec(sql) } }.exceptionOrNull()?.message

        assertThat(fails(planRuleInsert(policyId, "MONTHLY", 13))).contains("ck_contract_pricing_plan_rule_values")
        assertThat(fails(planRuleInsert(policyId, "QUARTERLY", 3))).contains("ck_contract_pricing_plan_rule_values")
        assertThat(fails(tierInsert(policyId, 0, "3"))).contains("ck_contract_pricing_discount_tier_values")
        assertThat(fails(tierInsert(policyId, 7, "100.01"))).contains("ck_contract_pricing_discount_tier_values")
        assertThat(fails(tierInsert(policyId, 7, "-0.01"))).contains("ck_contract_pricing_discount_tier_values")
    }

    @Test
    fun `저장된 판이 검증을 통과하지 못하면 요청 오류가 아니라 서버 오류다`() {
        create(today)
        transaction(db) { exec("DELETE FROM reservation.contract_pricing_discount_tier WHERE payment_plan = 'MONTHLY' AND min_paid_stops = 1") }

        val ex = assertThrows<ServiceException> { transaction(db) { service.findAll(today) } }

        assertThat(ex.result).isEqualTo(CommonResult.SERVICE_ERROR)
    }

    /** 판 한 줄을 기본 더미 값에 [overrides]를 덮어 넣어 본다. 거절되면 오류 메시지를, 들어가면 null을 돌려주고 지운다. */
    private fun insertPolicyFails(overrides: Map<String, String>): String? {
        val values = linkedMapOf(
            "short_term_surcharge_monthly" to "12345",
            "short_term_max_months" to "5",
            "benefit_min_months" to "12",
            "benefit_max_months" to "12",
            "free_design_changes_per_year" to "3",
            "termination_notice_days" to "17",
            "billing_months_after_termination" to "2",
        ) + overrides
        val sql = """
            INSERT INTO reservation.contract_pricing_policy (id, effective_from, created_by, ${values.keys.joinToString()})
            VALUES (gen_random_uuid(), DATE '2031-01-01', gen_random_uuid(), ${values.values.joinToString()})
        """.trimIndent()
        val failure = runCatching { transaction(db) { exec(sql) } }.exceptionOrNull()?.message
        transaction(db) { ContractPricingPolicyTable.deleteAll() }

        return failure
    }

    private fun planRuleInsert(
        policyId: UUID,
        plan: String,
        bonusMonths: Int,
    ) =
        "INSERT INTO reservation.contract_pricing_plan_rule (id, policy_id, payment_plan, bonus_months) " +
            "VALUES (gen_random_uuid(), '$policyId', '$plan', $bonusMonths)"

    private fun tierInsert(
        policyId: UUID,
        minPaidStops: Int,
        rate: String,
    ) =
        "INSERT INTO reservation.contract_pricing_discount_tier (id, policy_id, payment_plan, min_paid_stops, discount_rate) " +
            "VALUES (gen_random_uuid(), '$policyId', 'MONTHLY', $minPaidStops, $rate)"

    /** 다른 세션이 행 잠금(유니크 인덱스 대기)에 걸릴 때까지 기다린다. */
    private fun awaitLockWait() {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)

        while (System.nanoTime() < deadline) {
            val waiting = transaction(db) {
                exec("SELECT count(*) FROM pg_stat_activity WHERE wait_event_type = 'Lock' AND datname = current_database()") { rs ->
                    rs.next()
                    rs.getInt(1)
                } ?: 0
            }
            if (waiting > 0) return
            Thread.sleep(20)
        }

        throw AssertionError("다른 세션이 유니크 인덱스 대기에 걸리지 않았다")
    }

    private fun tier(minPaidStops: Int, rate: String) = DiscountTier(minPaidStops, BigDecimal(rate))
}
