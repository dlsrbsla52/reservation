package com.media.bus.reservation.contract.service

import com.media.bus.common.exceptions.BusinessException
import com.media.bus.reservation.contract.dto.request.CreatePricingPolicyRequest
import com.media.bus.reservation.contract.pricing.DiscountTier
import com.media.bus.reservation.contract.pricing.PaymentPlan
import com.media.bus.reservation.contract.pricing.PricingRule
import com.media.bus.reservation.contract.result.ContractResult
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.math.BigDecimal
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.*

/** 판매 조건 등록 진입점의 입력 검증과 오늘 날짜(KST). 금액·비율·보너스 개월은 실제 판매 조건과 무관한 더미다 */
@DisplayName("ContractPricingPolicyFacade")
class ContractPricingPolicyFacadeTest {

    private val service = mockk<ContractPricingPolicyService>()
    private val utcEvening = Clock.fixed(Instant.parse("2026-12-31T15:30:00Z"), ZoneOffset.UTC)
    private val facade = ContractPricingPolicyFacade(service, utcEvening)
    private val kstToday = LocalDate.parse("2027-01-01")

    private fun plan(paymentPlan: PaymentPlan, vararg tiers: Pair<Int, String>) =
        CreatePricingPolicyRequest.Plan(paymentPlan, 3, tiers.map { DiscountTier(it.first, BigDecimal(it.second)) })

    private fun request(plans: List<CreatePricingPolicyRequest.Plan>) = CreatePricingPolicyRequest(
        effectiveFrom = LocalDate.parse("2027-02-01"),
        shortTermSurchargeMonthly = BigDecimal("12345"),
        shortTermMaxMonths = 5,
        benefitMinMonths = 12,
        benefitMaxMonths = 12,
        freeDesignChangesPerYear = 3,
        terminationNoticeDays = 17,
        billingMonthsAfterTermination = 2,
        plans = plans,
    )

    private val validPlans = listOf(plan(PaymentPlan.MONTHLY, 1 to "0", 3 to "3"), plan(PaymentPlan.LUMP_SUM, 1 to "11"))

    @Test
    fun `등록은 납부 방식별 조건을 저장 자릿수로 맞춘 PricingRule 로 바꾸고 한국 시간 오늘을 넘긴다`() {
        val adminId = UUID.randomUUID()
        val rule = slot<PricingRule>()
        every { service.create(LocalDate.parse("2027-02-01"), capture(rule), adminId, kstToday) } returns mockk()

        facade.createPolicy(request(validPlans), adminId)

        assertThat(rule.captured.termsOf(PaymentPlan.MONTHLY).discountRateFor(3)).isEqualTo(BigDecimal("3.00"))
        assertThat(rule.captured.termsOf(PaymentPlan.LUMP_SUM).discountRateFor(1)).isEqualTo(BigDecimal("11.00"))
        assertThat(rule.captured.shortTermSurchargeMonthly).isEqualTo(BigDecimal("12345.00"))
    }

    @Test
    fun `같은 납부 방식을 두 번 보내면 거절하고 저장하지 않는다`() {
        val plans = listOf(plan(PaymentPlan.MONTHLY, 1 to "0"), plan(PaymentPlan.MONTHLY, 1 to "3"), plan(PaymentPlan.LUMP_SUM, 1 to "0"))

        val ex = assertThrows<BusinessException> { facade.createPolicy(request(plans), UUID.randomUUID()) }

        assertThat(ex.result).isEqualTo(ContractResult.PRICING_POLICY_INVALID_PLAN_TERMS)
        verify(exactly = 0) { service.create(any(), any(), any(), any()) }
    }

    @Test
    fun `잘못된 할인 구간은 저장하지 않는다`() {
        val plans = listOf(plan(PaymentPlan.MONTHLY, 3 to "3"), plan(PaymentPlan.LUMP_SUM, 1 to "0"))

        val ex = assertThrows<BusinessException> { facade.createPolicy(request(plans), UUID.randomUUID()) }

        assertThat(ex.result).isEqualTo(ContractResult.PRICING_POLICY_INVALID_DISCOUNT_TIERS)
        verify(exactly = 0) { service.create(any(), any(), any(), any()) }
    }

    @Test
    fun `목록과 삭제도 한국 시간 오늘을 기준으로 한다`() {
        val policyId = UUID.randomUUID()
        val today = slot<() -> LocalDate>()
        every { service.findAll(kstToday) } returns emptyList()
        every { service.delete(policyId, capture(today)) } returns mockk()

        facade.getPolicies()
        facade.deletePolicy(policyId)

        verify(exactly = 1) { service.findAll(kstToday) }
        assertThat(today.captured()).isEqualTo(kstToday)
    }
}
