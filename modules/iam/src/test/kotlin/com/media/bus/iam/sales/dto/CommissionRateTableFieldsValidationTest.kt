package com.media.bus.iam.sales.dto

import com.media.bus.iam.sales.entity.enums.SellerType
import jakarta.validation.Validation
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.math.BigDecimal
import java.time.LocalDate

class CommissionRateTableFieldsValidationTest {

    private val validator = Validation.buildDefaultValidatorFactory().validator

    @Test
    fun `단건 요율표 요청과 묶음의 요율표 칸은 같은 범위 검증을 받는다`() {
        val single = CreateCommissionRateTableRequest(
            SellerType.SALARIED,
            LocalDate.of(2030, 3, 15),
            BigDecimal("1.111"),
            BigDecimal("100.01"),
            -1,
            BigDecimal("-0.01"),
            false,
            null,
        )
        val bundled = CommissionRateTableValues(BigDecimal("1.111"), BigDecimal("100.01"), -1, BigDecimal("-0.01"), false)

        val singleViolations = validator.validate(single).map { it.propertyPath.toString() to it.message }
        val bundledViolations = validator.validate(bundled).map { it.propertyPath.toString() to it.message }

        assertThat(singleViolations).containsExactlyInAnyOrderElementsOf(bundledViolations)
        assertThat(bundledViolations.map { it.first }).containsExactlyInAnyOrder("baseRate", "premiumRate", "lowTierCount", "lowTierRate")
    }

    @Test
    fun `묶음 요청은 안에 든 요율표와 할증 자치구 칸도 검증한다`() {
        val request = CreateCommissionPolicyVersionsRequest(
            effectiveFrom = LocalDate.of(2030, 3, 15),
            reason = null,
            incentive = CommissionRateTableValues(BigDecimal("1.111"), BigDecimal("2.22"), null, null, null),
            salaried = null,
            premiumDistricts = List(101) { PremiumDistrictItem("SIDO-A", if (it == 0) " " else "GU-$it") },
        )

        val paths = validator.validate(request).map { it.propertyPath.toString() }

        assertThat(paths).containsExactlyInAnyOrder("incentive.baseRate", "premiumDistricts", "premiumDistricts[0].sigunguCode")
    }

    @Test
    fun `묶음 요청은 판을 하나도 보내지 않아도 형식 검증은 통과하고 빈 할증 자치구 목록도 받는다`() {
        val empty = CreateCommissionPolicyVersionsRequest(LocalDate.of(2030, 3, 15), null, null, null, null)
        val noDistricts = CreateCommissionPolicyVersionsRequest(LocalDate.of(2030, 3, 15), null, null, null, emptyList())

        assertThat(validator.validate(empty)).isEmpty()
        assertThat(validator.validate(noDistricts)).isEmpty()
    }
}
