package com.media.bus.reservation.contract.service

import com.media.bus.common.exceptions.BusinessException
import com.media.bus.reservation.contract.entity.ContractPricingPolicyEntity
import com.media.bus.reservation.contract.pricing.DiscountTier
import com.media.bus.reservation.contract.pricing.PaymentPlan
import com.media.bus.reservation.contract.pricing.PlanTerms
import com.media.bus.reservation.contract.pricing.PricingRule
import com.media.bus.reservation.contract.repository.ContractPricingPolicyRepository
import com.media.bus.reservation.contract.result.ContractResult
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.math.BigDecimal
import java.time.LocalDate
import java.util.*

/** 판매 조건 판의 적용 시작일 규칙. 저장 동작은 `ContractPricingPolicyPostgresIT`가 실제 DB로 확인한다 */
@DisplayName("ContractPricingPolicyService")
class ContractPricingPolicyServiceTest {

    private val repository = mockk<ContractPricingPolicyRepository>()
    private val service = ContractPricingPolicyService(repository)
    private val today = LocalDate.parse("2027-01-01")

    private val rule = PricingRule(
        planTerms = PaymentPlan.entries.associateWith { PlanTerms(3, listOf(DiscountTier(1, BigDecimal("3")))) },
        shortTermSurchargeMonthly = BigDecimal("12345"),
        shortTermMaxMonths = 5,
        benefitMinMonths = 12,
        benefitMaxMonths = 12,
        freeDesignChangesPerYear = 3,
        terminationNoticeDays = 17,
        billingMonthsAfterTermination = 2,
    )

    @Test
    fun `기준일에 적용되는 판이 없으면 409 다`() {
        every { repository.findEffectiveOn(today) } returns null

        val ex = assertThrows<BusinessException> { service.findRuleEffectiveOn(today) }

        assertThat(ex.result).isEqualTo(ContractResult.PRICING_POLICY_NOT_EFFECTIVE)
        assertThat(ex.httpStatus.value()).isEqualTo(409)
    }

    @Test
    fun `적용 시작일이 오늘 이전이면 등록하지 않는다`() {
        listOf(today, today.minusDays(1)).forEach { effectiveFrom ->
            val ex = assertThrows<BusinessException> { service.create(effectiveFrom, rule, UUID.randomUUID(), today) }

            assertThat(ex.result).isEqualTo(ContractResult.PRICING_POLICY_INVALID_EFFECTIVE_FROM)
        }
        verify(exactly = 0) { repository.existsByEffectiveFrom(any()) }
    }

    @Test
    fun `같은 적용 시작일의 판이 있으면 409 다`() {
        val tomorrow = today.plusDays(1)
        every { repository.existsByEffectiveFrom(tomorrow) } returns true

        val ex = assertThrows<BusinessException> { service.create(tomorrow, rule, UUID.randomUUID(), today) }

        assertThat(ex.result).isEqualTo(ContractResult.PRICING_POLICY_DUPLICATE_EFFECTIVE_FROM)
    }

    @Test
    fun `없는 판은 404 다`() {
        every { repository.findByIdForUpdate(any()) } returns null

        val ex = assertThrows<BusinessException> { service.delete(UUID.randomUUID()) { today } }

        assertThat(ex.result).isEqualTo(ContractResult.PRICING_POLICY_NOT_FOUND)
    }

    @Test
    fun `적용이 시작된 판은 지우지 않는다`() {
        listOf(today, today.minusDays(30)).forEach { effectiveFrom ->
            val policy = mockk<ContractPricingPolicyEntity> { every { this@mockk.effectiveFrom } returns effectiveFrom }
            every { repository.findByIdForUpdate(any()) } returns policy

            val ex = assertThrows<BusinessException> { service.delete(UUID.randomUUID()) { today } }

            assertThat(ex.result).isEqualTo(ContractResult.PRICING_POLICY_ALREADY_EFFECTIVE)
        }
        verify(exactly = 0) { repository.delete(any()) }
    }

    @Test
    fun `삭제는 판을 잠근 뒤의 오늘로 적용 여부를 정한다`() {
        val tomorrow = today.plusDays(1)
        var locked = false
        val policy = mockk<ContractPricingPolicyEntity> { every { effectiveFrom } returns tomorrow }
        every { repository.findByIdForUpdate(any()) } answers {
            locked = true
            policy
        }

        val ex = assertThrows<BusinessException> { service.delete(UUID.randomUUID()) { if (locked) tomorrow else today } }

        assertThat(ex.result).isEqualTo(ContractResult.PRICING_POLICY_ALREADY_EFFECTIVE)
        verify(exactly = 0) { repository.delete(any()) }
    }
}
