package com.media.bus.app.adapter

import com.media.bus.common.exceptions.BusinessException
import com.media.bus.common.result.type.CommonResult
import com.media.bus.common.web.wrapper.PageResult
import com.media.bus.iam.port.dto.reservation.AdminValueChange
import com.media.bus.iam.port.dto.reservation.CompleteToContractRequest
import com.media.bus.iam.port.dto.reservation.CreateContractRequest
import com.media.bus.iam.port.dto.reservation.CreatePricingPolicyRequest
import com.media.bus.iam.port.dto.reservation.PricingDiscountTier
import com.media.bus.iam.port.dto.reservation.PricingPlanTerms
import com.media.bus.reservation.contract.dto.request.AdminContractSearchCondition
import com.media.bus.reservation.contract.dto.response.AdminContractView
import com.media.bus.reservation.contract.dto.response.ContractPricingPolicyView
import com.media.bus.reservation.contract.entity.enums.ContractStatus
import com.media.bus.reservation.contract.entity.enums.PaymentCycle
import com.media.bus.reservation.contract.pricing.*
import com.media.bus.reservation.contract.result.ContractResult
import com.media.bus.reservation.contract.service.ContractPricingPolicyFacade
import com.media.bus.reservation.contract.service.InternalContractFacade
import com.media.bus.reservation.reservation.entity.enums.ReservationStatus
import com.media.bus.reservation.reservation.result.ReservationResult
import com.media.bus.reservation.reservation.service.ReservationFacade
import com.media.bus.reservation.support.ValueChange
import io.mockk.*
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.springframework.http.HttpStatus
import java.math.BigDecimal
import java.time.LocalDate
import java.time.OffsetDateTime
import java.util.*
import com.media.bus.reservation.contract.dto.request.CreatePricingPolicyRequest as ReservationCreatePricingPolicyRequest

@DisplayName("IamReservationAdminAdapter")
class IamReservationAdminAdapterTest {

    private val contractFacade = mockk<InternalContractFacade>()
    private val reservationFacade = mockk<ReservationFacade>()
    private val pricingPolicyFacade = mockk<ContractPricingPolicyFacade>()
    private val adapter = IamReservationAdminAdapter(contractFacade, reservationFacade, pricingPolicyFacade)
    private val now = OffsetDateTime.parse("2026-11-17T10:00:00+09:00")

    @Test
    fun `잘못된 계약 상태 문자열은 전체 조회로 바뀌지 않고 400 이다`() {
        val ex = assertThrows<BusinessException> {
            adapter.searchContracts(null, null, "NOT_A_STATUS", null, null, null, 0, 20)
        }

        assertThat(ex.result).isEqualTo(CommonResult.VALIDATION_FAIL)
        verify(exactly = 0) { contractFacade.searchContracts(any(), any(), any()) }
    }

    @Test
    fun `계약 검색은 상태를 enum 으로 넘기고 응답 enum 을 이름 문자열로 바꾼다`() {
        val condition = slot<AdminContractSearchCondition>()
        val view = AdminContractView(
            UUID.randomUUID(), UUID.randomUUID(), "1", "역", null, "계약", ContractStatus.ACTIVE, now, now,
            BigDecimal.TEN, null, PaymentCycle.MONTHLY, null, null, null, null, now,
        )
        every { contractFacade.searchContracts(capture(condition), 0, 20) } returns PageResult(listOf(view), 1, 20, 0)

        val page = adapter.searchContracts(null, null, "ACTIVE", null, null, null, 0, 20)

        assertThat(condition.captured.status).isEqualTo(ContractStatus.ACTIVE)
        assertThat(checkNotNull(page.items).single().status).isEqualTo("ACTIVE")
        assertThat(checkNotNull(page.items).single().paymentCycle).isEqualTo("MONTHLY")
        assertThat(checkNotNull(page.items).single().paymentMethod).isNull()
    }

    @Test
    fun `예약 검색의 잘못된 일시 문자열은 400 이다`() {
        val ex = assertThrows<BusinessException> {
            adapter.searchAdminReservations(null, null, null, "2026-13-40", null, 0, 20)
        }
        assertThat(ex.result).isEqualTo(CommonResult.VALIDATION_FAIL)
    }

    @Test
    fun `예약 상태 변경은 문자열을 enum 으로 바꿔 Facade 에 넘긴다(선점 캐시 해제는 Facade 가 맡음)`() {
        val id = UUID.randomUUID()
        val change = ValueChange(before = mapOf("status" to "PENDING"), after = mapOf("status" to "CANCELLED"))
        every { reservationFacade.updateReservationStatus(id, ReservationStatus.CANCELLED, "메모") } returns change

        val result = adapter.updateReservationStatus(id, "CANCELLED", "메모")

        assertThat(result).isEqualTo(AdminValueChange(change.before, change.after))

        verify(exactly = 1) { reservationFacade.updateReservationStatus(id, ReservationStatus.CANCELLED, "메모") }
    }

    @Test
    fun `제공자의 404는 500 으로 바꾸지 않고 그대로 전달한다`() {
        val notFound = BusinessException(ReservationResult.STOP_NOT_FOUND)
        every { contractFacade.createContract(any()) } throws notFound
        val request = CreateContractRequest(
            UUID.randomUUID(), "계약", BigDecimal.TEN, null, "MONTHLY", "CARD", null, null, now, now.plusMonths(1), null, null,
        )

        val ex = assertThrows<BusinessException> { adapter.createContract(request) }

        assertThat(ex).isSameAs(notFound)
        assertThat(ex.httpStatus).isEqualTo(HttpStatus.NOT_FOUND)
    }

    @Test
    fun `계약 전환에서 제공자의 404도 그대로 전달한다`() {
        val notFound = BusinessException(ReservationResult.STOP_NOT_FOUND)
        every { reservationFacade.completeReservationToContract(any(), any()) } throws notFound
        val request = CompleteToContractRequest("계약", BigDecimal.TEN, null, "MONTHLY", "CASH", now, now, null)

        val ex = assertThrows<BusinessException> { adapter.completeReservationToContract(UUID.randomUUID(), request) }

        assertThat(ex).isSameAs(notFound)
        assertThat(ex.httpStatus).isEqualTo(HttpStatus.NOT_FOUND)
    }

    @Test
    fun `계약 전환의 잘못된 납부 주기는 400 이고 Facade 를 부르지 않는다`() {
        val request = CompleteToContractRequest("계약", BigDecimal.TEN, null, "WEEKLY", "BANK_TRANSFER", now, now, null)

        assertThrows<BusinessException> { adapter.completeReservationToContract(UUID.randomUUID(), request) }

        verify(exactly = 0) { reservationFacade.completeReservationToContract(any(), any()) }
    }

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
