package com.media.bus.iam.sales.service

import com.media.bus.iam.auth.result.AuthResult
import com.media.bus.iam.sales.SalesTestDatabase
import com.media.bus.iam.sales.dto.CreateCommissionRateTableRequest
import com.media.bus.iam.sales.dto.CreatePremiumDistrictVersionRequest
import com.media.bus.iam.sales.dto.CreateSalesAgencyRateRequest
import com.media.bus.iam.sales.dto.PremiumDistrictItem
import com.media.bus.iam.sales.entity.enums.SellerType
import com.media.bus.iam.sales.repository.CommissionPremiumDistrictRepository
import com.media.bus.iam.sales.repository.CommissionRateTableRepository
import com.media.bus.iam.sales.repository.SalesAgencyRateRepository
import com.media.bus.iam.sales.repository.SalesAgencyRepository
import com.media.bus.iam.sales.salesCalendarOn
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.math.BigDecimal
import java.time.LocalDate
import java.util.*

class CommissionRateServiceTest {

    private val database = SalesTestDatabase()
    private val today = LocalDate.of(2030, 3, 15)
    private val monthStart = LocalDate.of(2030, 3, 1)
    private val service = CommissionRateService(
        CommissionRateTableRepository(), CommissionPremiumDistrictRepository(), SalesAgencyRepository(), SalesAgencyRateRepository(),
        salesCalendarOn(today),
    )
    private val adminId = UUID.randomUUID()

    @Test
    fun `급여형 요율표에 하위 구간 칸이 하나라도 빠지면 거절한다`() {
        listOf(
            salaried(today, lowTierCount = null),
            salaried(today, lowTierRate = null),
            salaried(today, premiumCountsTowardTier = null),
        ).forEach { request ->
            database.assertRejected(AuthResult.COMMISSION_RATE_TABLE_FIELD_REQUIRED) { service.createRateTable(request, adminId) }
        }
        assertThat(database.tx { service.findRateTables(null) }).isEmpty()
    }

    @Test
    fun `인센티브형 요율표에 하위 구간 칸을 넣으면 거절한다`() {
        val request = incentive(today, "1.11").copy(lowTierCount = 2)

        database.assertRejected(AuthResult.COMMISSION_RATE_TABLE_FIELD_NOT_ALLOWED) { service.createRateTable(request, adminId) }
    }

    @Test
    fun `지난달 말일 시작은 요율표와 할증 자치구와 대행사 요율 모두 거절하고 이번 달 1일 시작은 받는다`() {
        val lastMonthEnd = monthStart.minusDays(1)
        val agencyId = database.saveAgency(adminId)

        database.assertRejected(AuthResult.EFFECTIVE_FROM_BEFORE_OPEN_MONTH) { service.createRateTable(incentive(lastMonthEnd, "1.11"), adminId) }
        database.assertRejected(AuthResult.EFFECTIVE_FROM_BEFORE_OPEN_MONTH) {
            service.createPremiumDistrictVersion(CreatePremiumDistrictVersionRequest(lastMonthEnd, emptyList(), null), adminId)
        }
        database.assertRejected(AuthResult.EFFECTIVE_FROM_BEFORE_OPEN_MONTH) {
            service.createAgencyRate(agencyId, CreateSalesAgencyRateRequest(BigDecimal("1.11"), lastMonthEnd, null), adminId)
        }

        val accepted = database.tx {
            listOf(
                service.createRateTable(incentive(monthStart, "1.11"), adminId).after.effectiveFrom,
                service.createPremiumDistrictVersion(CreatePremiumDistrictVersionRequest(monthStart, emptyList(), null), adminId).after.effectiveFrom,
                service.createAgencyRate(agencyId, CreateSalesAgencyRateRequest(BigDecimal("1.11"), monthStart, null), adminId).after.effectiveFrom,
            )
        }
        assertThat(accepted).containsOnly(monthStart)
    }

    @Test
    fun `같은 시작일로 다시 등록하면 등록 순번이 하나 오르고 변경 전 값은 바로 앞 등록이다`() {
        val agencyId = database.saveAgency(adminId)
        val districts = listOf(PremiumDistrictItem("SIDO-A", "GU-1"))
        fun registerAll() = database.tx {
            Triple(
                service.createRateTable(incentive(today, "1.11"), adminId),
                service.createPremiumDistrictVersion(CreatePremiumDistrictVersionRequest(today, districts, null), adminId),
                service.createAgencyRate(agencyId, CreateSalesAgencyRateRequest(BigDecimal("1.11"), today, null), adminId),
            )
        }

        val first = registerAll()
        val second = registerAll()

        assertThat(listOf(first.first.after.revision, first.second.after.revision, first.third.after.revision)).containsOnly(1)
        assertThat(listOf(second.first.after.revision, second.second.after.revision, second.third.after.revision)).containsOnly(2)
        assertThat(second.first.before?.id).isEqualTo(first.first.after.id)
        assertThat(second.second.before?.id).isEqualTo(first.second.after.id)
        assertThat(second.third.before?.id).isEqualTo(first.third.after.id)
        assertThat(database.tx { service.findEffective(today) }.incentive?.id).isEqualTo(second.first.after.id)
    }

    @Test
    fun `새 요율표 판은 그 시작일에 그때까지 적용되던 판을 변경 전 값으로 돌려준다`() {
        val first = database.tx { service.createRateTable(salaried(today), adminId) }
        val second = database.tx { service.createRateTable(salaried(today.plusDays(30)).copy(baseRate = BigDecimal("3.33")), adminId) }

        assertThat(first.before).isNull()
        assertThat(first.after.effectiveFrom).isEqualTo(today)
        assertThat(second.before?.id).isEqualTo(first.after.id)
        assertThat(second.after.baseRate).isEqualByComparingTo("3.33")
        assertThat(database.tx { service.findRateTables(SellerType.SALARIED) }.map { it.id }).containsExactly(second.after.id, first.after.id)
        assertThat(database.tx { service.findRateTables(SellerType.INCENTIVE) }).isEmpty()
    }

    @Test
    fun `할증 자치구 목록에 같은 자치구가 두 번 있으면 거절한다`() {
        val duplicated = listOf(PremiumDistrictItem("SIDO-A", "GU-1"), PremiumDistrictItem("SIDO-A", " GU-1 "))

        database.assertRejected(AuthResult.PREMIUM_DISTRICT_DUPLICATED) {
            service.createPremiumDistrictVersion(CreatePremiumDistrictVersionRequest(today, duplicated, null), adminId)
        }
    }

    @Test
    fun `할증 자치구 판은 목록 전체를 저장하고 이전 판을 변경 전 값으로 돌려준다`() {
        val first = database.tx {
            service.createPremiumDistrictVersion(
                CreatePremiumDistrictVersionRequest(today, listOf(PremiumDistrictItem("SIDO-A", "GU-2"), PremiumDistrictItem("SIDO-A", "GU-1")), null),
                adminId,
            )
        }
        val second = database.tx {
            service.createPremiumDistrictVersion(CreatePremiumDistrictVersionRequest(today.plusDays(1), emptyList(), "더미"), adminId)
        }

        assertThat(first.after.districts.map { it.sigunguCode }).containsExactly("GU-1", "GU-2")
        assertThat(second.before?.districts).isEqualTo(first.after.districts)
        assertThat(database.tx { service.findPremiumDistrictVersions() }.map { it.districts.size }).containsExactly(0, 2)
    }

    @Test
    fun `없는 대행사의 요율은 등록하거나 조회할 수 없다`() {
        val unknown = UUID.randomUUID()

        database.assertRejected(AuthResult.SALES_AGENCY_NOT_FOUND) {
            service.createAgencyRate(unknown, CreateSalesAgencyRateRequest(BigDecimal("1.11"), today, null), adminId)
        }
        database.assertRejected(AuthResult.SALES_AGENCY_NOT_FOUND) { service.findAgencyRates(unknown) }
    }

    private fun incentive(from: LocalDate, baseRate: String) = CreateCommissionRateTableRequest(
        sellerType = SellerType.INCENTIVE,
        effectiveFrom = from,
        baseRate = BigDecimal(baseRate),
        premiumRate = BigDecimal("2.22"),
        lowTierCount = null,
        lowTierRate = null,
        premiumCountsTowardTier = null,
        reason = null,
    )

    private fun salaried(
        from: LocalDate,
        lowTierCount: Int? = 2,
        lowTierRate: BigDecimal? = BigDecimal("0.50"),
        premiumCountsTowardTier: Boolean? = false,
    ) = CreateCommissionRateTableRequest(
        sellerType = SellerType.SALARIED,
        effectiveFrom = from,
        baseRate = BigDecimal("1.11"),
        premiumRate = BigDecimal("2.22"),
        lowTierCount = lowTierCount,
        lowTierRate = lowTierRate,
        premiumCountsTowardTier = premiumCountsTowardTier,
        reason = "더미",
    )
}
