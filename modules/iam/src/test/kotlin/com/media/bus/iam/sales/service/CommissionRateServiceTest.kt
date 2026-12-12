package com.media.bus.iam.sales.service

import com.media.bus.iam.auth.result.AuthResult
import com.media.bus.iam.port.dto.stop.RegionInfo
import com.media.bus.iam.sales.SalesTestDatabase
import com.media.bus.iam.sales.TEST_REGIONS
import com.media.bus.iam.sales.commissionRateService
import com.media.bus.iam.sales.dto.*
import com.media.bus.iam.sales.entity.enums.SellerType
import com.media.bus.iam.sales.regionPortOf
import com.media.bus.iam.sales.repository.CommissionPremiumDistrictRepository
import com.media.bus.iam.sales.repository.CommissionRateTableRepository
import com.media.bus.iam.sales.repository.SalesAgencyRateRepository
import com.media.bus.iam.sales.repository.SalesAgencyRepository
import com.media.bus.iam.sales.salesCalendarOn
import io.mockk.spyk
import io.mockk.verifyOrder
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import java.math.BigDecimal
import java.time.LocalDate
import java.util.*

class CommissionRateServiceTest {

    private val database = SalesTestDatabase()
    private val today = LocalDate.of(2030, 3, 15)
    private val monthStart = LocalDate.of(2030, 3, 1)
    private val service = commissionRateService(salesCalendarOn(today))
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

        database.assertRejected(AuthResult.EFFECTIVE_FROM_BEFORE_OPEN_MONTH) {
            service.createRateTable(incentive(lastMonthEnd, "1.11"), adminId)
        }
        database.assertRejected(AuthResult.EFFECTIVE_FROM_BEFORE_OPEN_MONTH) {
            service.createPremiumDistrictVersion(CreatePremiumDistrictVersionRequest(lastMonthEnd, emptyList(), null), adminId)
        }
        database.assertRejected(AuthResult.EFFECTIVE_FROM_BEFORE_OPEN_MONTH) {
            service.createAgencyRate(agencyId, CreateSalesAgencyRateRequest(BigDecimal("1.11"), lastMonthEnd, null), adminId)
        }

        val accepted = database.tx {
            listOf(
                service.createRateTable(incentive(monthStart, "1.11"), adminId).after.effectiveFrom,
                service.createPremiumDistrictVersion(
                    CreatePremiumDistrictVersionRequest(monthStart, emptyList(), null),
                    adminId,
                ).after.effectiveFrom,
                service.createAgencyRate(
                    agencyId,
                    CreateSalesAgencyRateRequest(BigDecimal("1.11"), monthStart, null),
                    adminId,
                ).after.effectiveFrom,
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
                CreatePremiumDistrictVersionRequest(
                    today,
                    listOf(PremiumDistrictItem("SIDO-A", "GU-2"), PremiumDistrictItem("SIDO-A", "GU-1")),
                    null,
                ),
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

    @Test
    fun `묶음은 보낸 판만 같은 시작일과 사유로 쌓고 보내지 않은 판은 null이다`() {
        val districtsOnly = database.tx { service.createPolicyVersions(bundle(today, districts = emptyList()), adminId) }
        val ratesOnly = database.tx {
            service.createPolicyVersions(bundle(today.plusDays(1), incentive = incentiveValues(), salaried = salariedValues()), adminId)
        }
        val all = database.tx {
            service.createPolicyVersions(
                bundle(
                    today.plusDays(2),
                    incentive = incentiveValues(),
                    salaried = salariedValues(),
                    districts = listOf(PremiumDistrictItem(" SIDO-A ", "GU-1")),
                ),
                adminId,
            )
        }

        assertThat(listOf(districtsOnly.incentive, districtsOnly.salaried)).containsOnlyNulls()
        assertThat(districtsOnly.premiumDistricts?.after?.districts).isEmpty()
        assertThat(ratesOnly.premiumDistricts).isNull()
        assertThat(
            ratesOnly.incentive?.after?.sellerType to ratesOnly.salaried?.after?.sellerType,
        ).isEqualTo(SellerType.INCENTIVE to SellerType.SALARIED)
        assertThat(all.premiumDistricts?.after?.districts).containsExactly(PremiumDistrictItem("SIDO-A", "GU-1"))
        val created = listOfNotNull(all.incentive?.after, all.salaried?.after)
        assertThat(created.map { Triple(it.effectiveFrom, it.revision, it.reason) }).containsOnly(Triple(today.plusDays(2), 1, "더미"))
        assertThat(
            all.premiumDistricts?.after?.let {
                Triple(it.effectiveFrom, it.revision, it.reason)
            },
        ).isEqualTo(Triple(today.plusDays(2), 1, "더미"))
        assertThat(all.salaried?.after?.lowTierCount).isEqualTo(2)
        assertThat(all.incentive?.before?.id).isEqualTo(ratesOnly.incentive?.after?.id)
        assertThat(all.premiumDistricts?.before?.id).isEqualTo(districtsOnly.premiumDistricts?.after?.id)
        assertThat(database.tx { service.findRateTables(null) }).hasSize(4)
        assertThat(database.tx { service.findPremiumDistrictVersions() }).hasSize(2)
    }

    @Test
    fun `묶음의 판은 단건 등록과 같은 등록 순번을 이어 받는다`() {
        val single = database.tx { service.createRateTable(incentive(today, "1.11"), adminId) }

        val bundled = database.tx { service.createPolicyVersions(bundle(today, incentive = incentiveValues()), adminId) }

        assertThat(bundled.incentive?.after?.revision).isEqualTo(2)
        assertThat(bundled.incentive?.before?.id).isEqualTo(single.after.id)
        assertThat(database.tx { service.findEffective(today) }.incentive?.id).isEqualTo(bundled.incentive?.after?.id)
    }

    @Test
    fun `묶음에서 하나라도 단건 등록 규칙에 어긋나면 어느 판도 저장하지 않는다`() {
        val districts = listOf(PremiumDistrictItem("SIDO-A", "GU-1"))
        val duplicated = listOf(PremiumDistrictItem("SIDO-A", "GU-1"), PremiumDistrictItem("SIDO-A", " GU-1"))

        database.assertRejected(AuthResult.COMMISSION_RATE_TABLE_FIELD_REQUIRED) {
            service.createPolicyVersions(bundle(today, incentiveValues(), salariedValues().copy(lowTierRate = null), districts), adminId)
        }
        database.assertRejected(AuthResult.COMMISSION_RATE_TABLE_FIELD_NOT_ALLOWED) {
            service.createPolicyVersions(bundle(today, incentiveValues().copy(lowTierCount = 2), salariedValues(), districts), adminId)
        }
        database.assertRejected(AuthResult.PREMIUM_DISTRICT_DUPLICATED) {
            service.createPolicyVersions(bundle(today, incentiveValues(), salariedValues(), duplicated), adminId)
        }
        database.assertRejected(AuthResult.EFFECTIVE_FROM_BEFORE_OPEN_MONTH) {
            service.createPolicyVersions(bundle(monthStart.minusDays(1), incentiveValues(), salariedValues(), districts), adminId)
        }

        assertThat(database.tx { service.findRateTables(null) }).isEmpty()
        assertThat(database.tx { service.findPremiumDistrictVersions() }).isEmpty()
    }

    @Test
    fun `마지막 판을 만들다 실패하면 앞서 쌓은 요율표도 함께 되돌린다`() {
        val tooLongCode = "G".repeat(51)
        val lenient =
            commissionRateService(
                salesCalendarOn(today),
                regionPortOf(TEST_REGIONS + RegionInfo(tooLongCode, "긴구", RegionInfo.SIGUNGU, "SIDO-A", true)),
            )
        val tooLong = listOf(PremiumDistrictItem("SIDO-A", tooLongCode))

        assertThatThrownBy { database.tx { lenient.createPolicyVersions(bundle(today, incentiveValues(), salariedValues(), tooLong), adminId) } }
            .isInstanceOf(IllegalArgumentException::class.java)

        assertThat(database.tx { service.findRateTables(null) }).isEmpty()
        assertThat(database.tx { service.findPremiumDistrictVersions() }).isEmpty()
    }

    @Test
    fun `묶음에 아무 판도 없으면 거절한다`() {
        database.assertRejected(AuthResult.COMMISSION_POLICY_VERSIONS_EMPTY) { service.createPolicyVersions(bundle(today), adminId) }
    }

    @Test
    fun `묶음 등록은 보낸 순서와 상관없이 인센티브형과 급여형과 할증 자치구 순서로 잠근다`() {
        val rateTables = spyk(CommissionRateTableRepository())
        val premium = spyk(CommissionPremiumDistrictRepository())
        val spied =
            CommissionRateService(
                rateTables,
                premium,
                SalesAgencyRepository(),
                SalesAgencyRateRepository(),
                salesCalendarOn(today),
                regionPortOf(),
            )

        database.tx { spied.createPolicyVersions(bundle(today, incentiveValues(), salariedValues(), emptyList()), adminId) }

        verifyOrder {
            rateTables.lockSellerType(SellerType.INCENTIVE)
            rateTables.lockSellerType(SellerType.SALARIED)
            premium.lockVersions()
        }
    }

    @Test
    fun `할증 자치구는 사용 중인 시군구와 그 상위 시도일 때만 받고 단건과 묶음 모두 같은 규칙이다`() {
        val invalid = listOf(
            PremiumDistrictItem("SIDO-A", "GU-404"),
            PremiumDistrictItem("SIDO-404", "GU-1"),
            PremiumDistrictItem("SIDO-B", "GU-1"),
            PremiumDistrictItem("SIDO-A", "GU-9"),
            PremiumDistrictItem("GU-1", "GU-2"),
            PremiumDistrictItem("SIDO-A", "SIDO-A"),
        )

        invalid.forEach { district ->
            val districts = listOf(PremiumDistrictItem("SIDO-A", "GU-2"), district)
            database.assertRejected(AuthResult.PREMIUM_DISTRICT_REGION_INVALID) {
                service.createPremiumDistrictVersion(CreatePremiumDistrictVersionRequest(today, districts, null), adminId)
            }
            database.assertRejected(AuthResult.PREMIUM_DISTRICT_REGION_INVALID) {
                service.createPolicyVersions(bundle(today, incentive = incentiveValues(), districts = districts), adminId)
            }
        }
        val accepted = database.tx {
            service.createPremiumDistrictVersion(
                CreatePremiumDistrictVersionRequest(
                    today,
                    listOf(PremiumDistrictItem(" SIDO-B", "GU-3 "), PremiumDistrictItem("SIDO-A", "GU-1")),
                    null,
                ),
                adminId,
            )
        }

        assertThat(accepted.after.districts.map { it.sigunguCode }).containsExactly("GU-1", "GU-3")
        assertThat(database.tx { service.findRateTables(null) }).isEmpty()
        assertThat(database.tx { service.findPremiumDistrictVersions() }).hasSize(1)
    }

    private fun bundle(
        from: LocalDate,
        incentive: CommissionRateTableValues? = null,
        salaried: CommissionRateTableValues? = null,
        districts: List<PremiumDistrictItem>? = null,
    ) = CreateCommissionPolicyVersionsRequest(from, "더미", incentive, salaried, districts)

    private fun incentiveValues() = CommissionRateTableValues(BigDecimal("1.11"), BigDecimal("2.22"), null, null, null)

    private fun salariedValues() = CommissionRateTableValues(BigDecimal("1.11"), BigDecimal("2.22"), 2, BigDecimal("0.50"), false)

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
