package com.media.bus.settlement.rate

import com.media.bus.common.exceptions.ServiceException
import com.media.bus.settlement.result.SettlementResult
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import java.math.BigDecimal
import java.time.OffsetDateTime
import java.util.*

@DisplayName("인센티브형·대행사 요율 적용")
class FlatRateApplierTest {

    private val dummyBaseRate = BigDecimal("2")
    private val dummyPremiumRate = BigDecimal("3")
    private val dummyAgencyRate = BigDecimal("4")
    private val signedAt = OffsetDateTime.parse("2026-11-02T09:00:00+09:00")

    private val regularId = UUID.fromString("00000000-0000-7000-8000-000000000001")
    private val premiumId = UUID.fromString("00000000-0000-7000-8000-000000000002")
    private val freeId = UUID.fromString("00000000-0000-7000-8000-000000000003")

    private val items = listOf(
        SaleItem(freeId, signedAt, BigDecimal("0"), premiumDistrict = true, free = true),
        SaleItem(premiumId, signedAt, BigDecimal("23000"), premiumDistrict = true, free = false),
        SaleItem(regularId, signedAt, BigDecimal("11000"), premiumDistrict = false, free = false),
    )

    private val incentiveRule = IncentiveRule(baseRate = dummyBaseRate, premiumRate = dummyPremiumRate)
    private val agencyRule = AgencyRule(rate = dummyAgencyRate)

    @Test
    fun `인센티브형은 할증 자치구에 할증 요율, 그 밖에 기본 요율, 무상 정류장에 0%를 준다`() {
        val result = FlatRateApplier.apply(items, incentiveRule)

        assertThat(result).containsExactly(
            AppliedRate(regularId, BigDecimal("2.00"), RateBasis.BASE, null),
            AppliedRate(premiumId, BigDecimal("3.00"), RateBasis.PREMIUM, null),
            AppliedRate(freeId, BigDecimal("0.00"), RateBasis.FREE, null),
        )
    }

    @Test
    fun `대행사는 자치구와 관계없이 고정 요율을 주고 무상 정류장에 0%를 준다`() {
        val result = FlatRateApplier.apply(items, agencyRule)

        assertThat(result).containsExactly(
            AppliedRate(regularId, BigDecimal("4.00"), RateBasis.AGENCY, null),
            AppliedRate(premiumId, BigDecimal("4.00"), RateBasis.AGENCY, null),
            AppliedRate(freeId, BigDecimal("0.00"), RateBasis.FREE, null),
        )
    }

    @Test
    fun `요율의 소수 자릿수가 달라도 결과 객체가 같다`() {
        val scaledIncentive = IncentiveRule(baseRate = BigDecimal("2.000"), premiumRate = BigDecimal("3.0"))
        val scaledAgency = AgencyRule(rate = BigDecimal("4.00"))

        assertThat(FlatRateApplier.apply(items, scaledIncentive)).isEqualTo(FlatRateApplier.apply(items, incentiveRule))
        assertThat(FlatRateApplier.apply(items, scaledAgency)).isEqualTo(FlatRateApplier.apply(items, agencyRule))
    }

    @Test
    fun `같은 계약이 두 번 들어오면 인센티브형·대행사 모두 거절한다`() {
        val duplicated = items + items.first { it.contractId == regularId }

        val errors = listOf(
            assertThrows<ServiceException> { FlatRateApplier.apply(duplicated, incentiveRule) },
            assertThrows<ServiceException> { FlatRateApplier.apply(duplicated, agencyRule) },
        )

        assertThat(errors.map { it.result }).containsOnly(SettlementResult.DUPLICATE_SALE_CONTRACT)
    }

    @ParameterizedTest
    @ValueSource(strings = ["-0.01", "100.01"])
    fun `인센티브형·대행사 요율표의 요율이 0 이상 100 이하가 아니면 거절한다`(rate: String) {
        val invalid = BigDecimal(rate)
        val errors = listOf(
            assertThrows<ServiceException> { IncentiveRule(baseRate = invalid, premiumRate = dummyPremiumRate) },
            assertThrows<ServiceException> { IncentiveRule(baseRate = dummyBaseRate, premiumRate = invalid) },
            assertThrows<ServiceException> { AgencyRule(rate = invalid) },
        )

        assertThat(errors.map { it.result }).containsOnly(SettlementResult.INVALID_COMMISSION_RATE)
    }

    @Test
    fun `요율표의 판매자 유형은 규칙 종류에서 정해진다`() {
        val incentive: StaffRateRule = incentiveRule
        val salaried: StaffRateRule = SalariedRule(
            baseRate = dummyBaseRate,
            premiumRate = dummyPremiumRate,
            lowTierCount = 0,
            lowTierRate = dummyBaseRate,
            premiumCountsTowardTier = false,
        )

        assertThat(incentive.sellerType).isEqualTo(SellerType.INCENTIVE)
        assertThat(salaried.sellerType).isEqualTo(SellerType.SALARIED)
    }
}
