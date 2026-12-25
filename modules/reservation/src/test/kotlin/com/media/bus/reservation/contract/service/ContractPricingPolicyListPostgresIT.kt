package com.media.bus.reservation.contract.service

import com.media.bus.reservation.contract.dto.response.ContractPricingPolicyView
import com.media.bus.reservation.contract.pricing.DiscountTier
import com.media.bus.reservation.contract.pricing.PaymentPlan
import com.media.bus.reservation.contract.pricing.PlanTerms
import com.media.bus.reservation.contract.pricing.PricingRule
import com.media.bus.reservation.reservation.hold.StopHoldGate
import com.media.bus.reservation.reservation.port.StopLookupPort
import com.media.bus.reservation.support.PostgresIt
import com.media.bus.reservation.support.await
import com.media.bus.reservation.support.reservationTestContext
import io.mockk.mockk
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.junit.jupiter.api.Timeout
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable
import org.springframework.context.annotation.AnnotationConfigApplicationContext
import java.math.BigDecimal
import java.sql.Connection
import java.time.LocalDate
import java.util.*

/** 판매 조건 목록을 읽는 도중 판이 지워져도 온전한 판만 돌려주는지 본다 (실제 PostgreSQL 필요, 기본 비활성). 금액과 비율은 더미다 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@EnabledIfEnvironmentVariable(named = "RESERVATION_IT_JDBC_URL", matches = ".+")
@Timeout(60)
@DisplayName("판매 조건 목록과 삭제의 겹침")
class ContractPricingPolicyListPostgresIT {

    private val today = LocalDate.parse("2027-01-01")
    private val rule = PricingRule(
        planTerms = PaymentPlan.entries.associateWith {
            PlanTerms(3, listOf(DiscountTier(1, BigDecimal("0")), DiscountTier(5, BigDecimal("11"))))
        },
        shortTermSurchargeMonthly = BigDecimal("12345"),
        shortTermMaxMonths = 5,
        benefitMinMonths = 12,
        benefitMaxMonths = 12,
        freeDesignChangesPerYear = 3,
        terminationNoticeDays = 17,
        billingMonthsAfterTermination = 2,
    ).normalized()

    private lateinit var postgres: PostgresIt
    private lateinit var context: AnnotationConfigApplicationContext
    private lateinit var service: ContractPricingPolicyService

    @BeforeAll
    fun setUp() {
        postgres = PostgresIt("reservation_it_pricing_list")
        context = reservationTestContext(postgres.dataSource(), mockk<StopLookupPort>(), mockk<StopHoldGate>())
        service = context.getBean(ContractPricingPolicyService::class.java)
    }

    @AfterAll
    fun tearDown() {
        postgres.close()
        context.close()
    }

    private fun create(effectiveFrom: LocalDate): UUID =
        service.create(effectiveFrom, rule, UUID.randomUUID(), effectiveFrom.minusDays(1)).id

    private fun Connection.executeSql(sql: String) {
        createStatement().use { it.execute(sql) }
    }

    /** 자식 표를 잠근 연결이 목록 조회를 기다리게 한 뒤 [policyId] 판을 자식까지 지우고 커밋한다. 그 조회의 결과를 돌려준다 */
    private fun listWhileDeleting(policyId: UUID): Result<List<ContractPricingPolicyView>> = postgres.monitor.connection.use { connection ->
        connection.autoCommit = false
        connection.executeSql("LOCK TABLE reservation.contract_pricing_plan_rule IN ACCESS EXCLUSIVE MODE")
        val listing = postgres.submit { service.findAll(today) }
        postgres.awaitLockWaiters(1)
        connection.executeSql("DELETE FROM reservation.contract_pricing_discount_tier WHERE policy_id = '$policyId'")
        connection.executeSql("DELETE FROM reservation.contract_pricing_plan_rule WHERE policy_id = '$policyId'")
        connection.executeSql("DELETE FROM reservation.contract_pricing_policy WHERE id = '$policyId'")
        connection.commit()

        listing.await()
    }

    @Test
    fun `목록이 판을 읽은 뒤 그 판이 지워져도 예외 없이 자식까지 온전한 판만 돌려준다`() {
        val kept = create(today)
        val deleted = create(today.plusDays(1))

        val listed = listWhileDeleting(deleted)

        assertThat(listed.exceptionOrNull()).isNull()
        val views = listed.getOrThrow()
        assertThat(views.map { it.id }).contains(kept).isSubsetOf(kept, deleted)
        assertThat(views.map { it.rule }).containsOnly(rule)
        assertThat(service.findAll(today).map { it.id }).containsExactly(kept)
    }
}
