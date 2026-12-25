package com.media.bus.app.adapter

import com.media.bus.common.exceptions.BusinessException
import com.media.bus.common.result.type.CommonResult
import com.media.bus.iam.port.dto.reservation.CreatePricingPolicyRequest
import com.media.bus.iam.port.dto.reservation.PricingDiscountTier
import com.media.bus.iam.port.dto.reservation.PricingPlanTerms
import com.media.bus.reservation.contract.dto.response.ContractPricingPolicyView
import com.media.bus.reservation.contract.pricing.*
import com.media.bus.reservation.contract.result.ContractResult
import com.media.bus.reservation.contract.service.ContractPricingPolicyFacade
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.math.BigDecimal
import java.time.LocalDate
import java.time.OffsetDateTime
import java.util.*
import com.media.bus.reservation.contract.dto.request.CreatePricingPolicyRequest as ReservationCreatePricingPolicyRequest

@DisplayName("IamContractPricingAdminAdapter")
class IamContractPricingAdminAdapterTest {

    private val pricingPolicyFacade = mockk<ContractPricingPolicyFacade>()
    private val adapter = IamContractPricingAdminAdapter(pricingPolicyFacade)
    private val now = OffsetDateTime.parse("2026-11-17T10:00:00+09:00")

    @Test
    fun `판매 조건 등록은 납부 방식 문자열을 enum 으로 바꾸고 응답은 납부 방식 순서와 이름 문자열로 돌려준다`() {
        val captured = slot<ReservationCreatePricingPolicyRequest>()
        val adminId = UUID.randomUUID()
        every { pricingPolicyFacade.createPolicy(capture(captured), adminId) } answers { pricingView(PricingPolicyState.SCHEDULED) }

        val info = adapter.createPricingPolicy(pricingRequest(firstPlan = "LUMP_SUM", secondPlan = "MONTHLY"), adminId)

        assertThat(captured.captured.plans.map { it.paymentPlan }).containsExactly(PaymentPlan.LUMP_SUM, PaymentPlan.MONTHLY)
        assertThat(
            captured.captured.plans.first().discountTiers,
        ).containsExactly(DiscountTier(1, BigDecimal("0")), DiscountTier(3, BigDecimal("3")))
        assertThat(captured.captured.shortTermSurchargeMonthly).isEqualTo(BigDecimal("12345"))
        assertThat(info.state).isEqualTo("SCHEDULED")
        assertThat(info.plans.map { it.paymentPlan }).containsExactly("MONTHLY", "LUMP_SUM")
        assertThat(info.plans.first().discountTiers.map { it.discountRate }).containsExactly(BigDecimal("0"), BigDecimal("3"))
        assertThat(info.terminationNoticeDays).isEqualTo(17)
    }

    @Test
    fun `판매 조건의 잘못된 납부 방식은 400 이고 Facade 를 부르지 않는다`() {
        val ex = assertThrows<BusinessException> { adapter.createPricingPolicy(pricingRequest(firstPlan = "QUARTERLY"), UUID.randomUUID()) }

        assertThat(ex.result).isEqualTo(CommonResult.VALIDATION_FAIL)
        verify(exactly = 0) { pricingPolicyFacade.createPolicy(any(), any()) }
    }

    @Test
    fun `판매 조건 삭제의 409 는 그대로 전달한다`() {
        val conflict = BusinessException(ContractResult.PRICING_POLICY_ALREADY_EFFECTIVE)
        every { pricingPolicyFacade.deletePolicy(any()) } throws conflict

        val ex = assertThrows<BusinessException> { adapter.deletePricingPolicy(UUID.randomUUID()) }

        assertThat(ex).isSameAs(conflict)
    }

    private fun pricingRequest(firstPlan: String, secondPlan: String = "LUMP_SUM") = CreatePricingPolicyRequest(
        effectiveFrom = LocalDate.parse("2027-01-01"),
        shortTermSurchargeMonthly = BigDecimal("12345"),
        shortTermMaxMonths = 5,
        benefitMinMonths = 12,
        benefitMaxMonths = 12,
        freeDesignChangesPerYear = 3,
        terminationNoticeDays = 17,
        billingMonthsAfterTermination = 2,
        plans = listOf(
            PricingPlanTerms(firstPlan, 3, listOf(PricingDiscountTier(1, BigDecimal("0")), PricingDiscountTier(3, BigDecimal("3")))),
            PricingPlanTerms(secondPlan, 5, listOf(PricingDiscountTier(1, BigDecimal("1.5")))),
        ),
    )

    private fun pricingView(state: PricingPolicyState) = ContractPricingPolicyView(
        id = UUID.randomUUID(),
        effectiveFrom = LocalDate.parse("2027-01-01"),
        state = state,
        rule = PricingRule(
            planTerms = mapOf(
                PaymentPlan.LUMP_SUM to PlanTerms(5, listOf(DiscountTier(1, BigDecimal("1.5")))),
                PaymentPlan.MONTHLY to PlanTerms(3, listOf(DiscountTier(1, BigDecimal("0")), DiscountTier(3, BigDecimal("3")))),
            ),
            shortTermSurchargeMonthly = BigDecimal("12345"),
            shortTermMaxMonths = 5,
            benefitMinMonths = 12,
            benefitMaxMonths = 12,
            freeDesignChangesPerYear = 3,
            terminationNoticeDays = 17,
            billingMonthsAfterTermination = 2,
        ),
        createdBy = UUID.randomUUID(),
        createdAt = now,
    )
}
