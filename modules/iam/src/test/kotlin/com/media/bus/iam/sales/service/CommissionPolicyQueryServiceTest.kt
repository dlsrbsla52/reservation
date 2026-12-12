package com.media.bus.iam.sales.service

import com.media.bus.contract.entity.member.MemberType
import com.media.bus.iam.admin.entity.ContractCommissionOverrideEntity
import com.media.bus.iam.admin.repository.ContractCommissionOverrideRepository
import com.media.bus.iam.sales.SalesTestDatabase
import com.media.bus.iam.sales.entity.CommissionPremiumDistrictVersionEntity
import com.media.bus.iam.sales.entity.CommissionRateTableEntity
import com.media.bus.iam.sales.entity.SalesAgencyEntity
import com.media.bus.iam.sales.entity.SalesAgencyRateEntity
import com.media.bus.iam.sales.entity.SellerTypePeriodEntity
import com.media.bus.iam.sales.entity.enums.SellerType
import com.media.bus.iam.sales.query.DistrictKey
import com.media.bus.iam.sales.repository.CommissionPremiumDistrictRepository
import com.media.bus.iam.sales.repository.CommissionRateTableRepository
import com.media.bus.iam.sales.repository.SalesAgencyRateRepository
import com.media.bus.iam.sales.repository.SellerTypePeriodRepository
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.math.BigDecimal
import java.time.LocalDate
import java.util.*

class CommissionPolicyQueryServiceTest {

    private val database = SalesTestDatabase()
    private val service = CommissionPolicyQueryService(
        CommissionRateTableRepository(),
        CommissionPremiumDistrictRepository(),
        SalesAgencyRateRepository(),
        SellerTypePeriodRepository(),
        ContractCommissionOverrideRepository(),
    )
    private val adminId = UUID.randomUUID()
    private val start = LocalDate.of(2031, 1, 10)

    @Test
    fun `요율표와 할증 자치구는 새 판 시작일 전날에는 이전 판을 당일에는 새 판을 고른다`() {
        val old = database.tx {
            Triple(incentive(start, "1.11"), salaried(start, "1.11"), premium(start, 1, "GU-1"))
        }
        val new = database.tx {
            Triple(
                incentive(start.plusDays(20), "2.22"),
                salaried(start.plusDays(20), "2.22"),
                premium(start.plusDays(20), 1, "GU-2"),
            )
        }

        val before = database.tx { service.rateTablesOn(start.plusDays(19)) }
        val on = database.tx { service.rateTablesOn(start.plusDays(20)) }
        val none = database.tx { service.rateTablesOn(start.minusDays(1)) }

        assertThat(
            listOf(before.incentive?.id, before.salaried?.id, before.premiumDistricts?.id),
        ).containsExactly(old.first, old.second, old.third)
        assertThat(listOf(on.incentive?.id, on.salaried?.id, on.premiumDistricts?.id)).containsExactly(new.first, new.second, new.third)
        assertThat(on.incentive?.baseRate).isEqualByComparingTo("2.22")
        assertThat(on.salaried?.lowTierCount).isEqualTo(2)
        assertThat(on.premiumDistricts?.districts).containsExactly(DistrictKey("SIDO-A", "GU-2"))
        assertThat(listOf(none.incentive, none.salaried, none.premiumDistricts)).containsOnlyNulls()
    }

    @Test
    fun `같은 시작일의 판은 등록 시각이나 ID가 아니라 등록 순번이 큰 판을 고른다`() {
        val agency = database.tx { SalesAgencyEntity.create("대행사-${UUID.randomUUID()}", adminId) }
        val corrected = database.tx {
            Triple(
                incentive(start, "1.12", revision = 2),
                premium(start, 2, "GU-2"),
                SalesAgencyRateEntity.create(agency, BigDecimal("1.12"), start, 2, null, adminId).id.value,
            )
        }
        database.tx {
            incentive(start, "1.11", revision = 1)
            premium(start, 1, "GU-1")
            SalesAgencyRateEntity.create(agency, BigDecimal("1.11"), start, 1, null, adminId)
        }
        val agencyId = database.tx { agency.id.value }

        val tables = database.tx { service.rateTablesOn(start) }
        val rates = database.tx { service.agencyRatesOn(listOf(agencyId), start) }

        assertThat(tables.incentive?.id).isEqualTo(corrected.first)
        assertThat(tables.premiumDistricts?.id).isEqualTo(corrected.second)
        assertThat(rates[agencyId]?.id).isEqualTo(corrected.third)
    }

    @Test
    fun `대행사 요율은 대행사별로 기준일의 판을 고르고 판이 없는 대행사는 뺀다`() {
        val (first, second, empty) = database.tx { List(3) { SalesAgencyEntity.create("대행사-$it-${UUID.randomUUID()}", adminId) } }
        val (firstOld, firstNew, secondOnly) = database.tx {
            listOf(
                SalesAgencyRateEntity.create(first, BigDecimal("1.11"), start, 1, null, adminId).id.value,
                SalesAgencyRateEntity.create(first, BigDecimal("2.22"), start.plusDays(5), 1, null, adminId).id.value,
                SalesAgencyRateEntity.create(second, BigDecimal("3.33"), start.plusDays(1), 1, null, adminId).id.value,
            )
        }
        val ids = database.tx { listOf(first.id.value, second.id.value, empty.id.value) }

        val day4 = database.tx { service.agencyRatesOn(ids, start.plusDays(4)) }
        val day5 = database.tx { service.agencyRatesOn(ids, start.plusDays(5)) }

        assertThat(day4.mapValues { it.value.id }).isEqualTo(mapOf(ids[0] to firstOld, ids[1] to secondOnly))
        assertThat(day5[ids[0]]?.id).isEqualTo(firstNew)
        assertThat(day5[ids[0]]?.rate).isEqualByComparingTo("2.22")
        assertThat(day5).doesNotContainKey(ids[2])
    }

    @Test
    fun `판매자 유형은 기준일이 기간 안에 든 회원만 돌려준다`() {
        val salaried = database.saveMember(MemberType.ADMIN_USER)
        val incentive = database.saveMember(MemberType.ADMIN_USER)
        val ended = database.saveMember(MemberType.ADMIN_USER)
        database.tx {
            SellerTypePeriodEntity.create(salaried, SellerType.INCENTIVE, start, start.plusDays(9), null, null, adminId)
            SellerTypePeriodEntity.create(salaried, SellerType.SALARIED, start.plusDays(10), null, null, null, adminId)
            SellerTypePeriodEntity.create(incentive, SellerType.INCENTIVE, start, null, null, null, adminId)
            SellerTypePeriodEntity.create(ended, SellerType.SALARIED, start, start.plusDays(3), null, null, adminId)
        }

        val day9 = database.tx { service.sellerTypesOn(listOf(salaried, incentive, ended), start.plusDays(9)) }
        val day10 = database.tx { service.sellerTypesOn(listOf(salaried, incentive, ended), start.plusDays(10)) }

        assertThat(day9.mapValues { it.value.sellerType }).isEqualTo(mapOf(salaried to SellerType.INCENTIVE, incentive to SellerType.INCENTIVE))
        assertThat(day10.mapValues { it.value.sellerType }).isEqualTo(mapOf(salaried to SellerType.SALARIED, incentive to SellerType.INCENTIVE))
    }

    @Test
    fun `계약 오버라이드는 있는 계약만 돌려준다`() {
        val contract = UUID.randomUUID()
        val seller = UUID.randomUUID()
        database.tx { ContractCommissionOverrideEntity.create(contract, seller, BigDecimal("0.00"), adminId) }

        val overrides = database.tx { service.overrides(listOf(contract, UUID.randomUUID())) }

        assertThat(overrides.keys).containsExactly(contract)
        assertThat(overrides.getValue(contract).contractId).isEqualTo(contract)
        assertThat(overrides.getValue(contract).rate).isEqualByComparingTo("0")
        assertThat(database.tx { service.overrides(emptyList()) }).isEmpty()
    }

    private fun incentive(
        from: LocalDate,
        baseRate: String,
        revision: Int = 1,
    ): UUID = CommissionRateTableEntity.create(
        SellerType.INCENTIVE, from, revision, BigDecimal(baseRate), BigDecimal("9.99"), null, null, null, null, adminId,
    ).id.value

    private fun salaried(from: LocalDate, baseRate: String): UUID = CommissionRateTableEntity.create(
        SellerType.SALARIED, from, 1, BigDecimal(baseRate), BigDecimal("9.99"), 2, BigDecimal("0.50"), false, null, adminId,
    ).id.value

    private fun premium(
        from: LocalDate,
        revision: Int,
        sigungu: String,
    ): UUID =
        CommissionPremiumDistrictVersionEntity.create(from, revision, listOf("SIDO-A" to sigungu), null, adminId).id.value
}
