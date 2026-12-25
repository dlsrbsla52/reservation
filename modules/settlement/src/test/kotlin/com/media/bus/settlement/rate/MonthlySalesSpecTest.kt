package com.media.bus.settlement.rate

import com.media.bus.common.exceptions.ServiceException
import com.media.bus.settlement.result.SettlementResult
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import java.math.BigDecimal
import java.time.OffsetDateTime
import java.time.YearMonth
import java.util.*

@DisplayName("판매자·체결 월별 판매 묶음 완료 조건")
class MonthlySalesSpecTest {

    private val sellerA = UUID.fromString("00000000-0000-7000-9000-000000000001")
    private val sellerB = UUID.fromString("00000000-0000-7000-9000-000000000002")
    private val october = YearMonth.of(2026, 10)
    private val november = YearMonth.of(2026, 11)
    private val inOctober = "2026-10-12T09:00:00+09:00"
    private val inNovember = "2026-11-12T09:00:00+09:00"
    private val district = DistrictCode(sidoCode = "11", sigunguCode = "110")

    private fun id(n: Int): UUID = UUID.fromString("00000000-0000-7000-8000-%012d".format(n))

    private fun record(
        n: Int,
        sellerId: UUID = sellerA,
        signedAt: String = inNovember,
        amount: String = "11000",
        district: DistrictCode = this.district,
        free: Boolean = false,
    ) = SaleRecord(
        contractId = id(n),
        sellerId = sellerId,
        signedAt = OffsetDateTime.parse(signedAt),
        monthlyAmount = BigDecimal(amount),
        district = district,
        free = free,
    )

    @Test
    fun `두 판매자의 두 달 판매를 섞어 넣어도 순위가 묶음마다 1부터 매겨진다`() {
        val records = listOf(
            record(1, sellerA, inOctober, "31000"),
            record(2, sellerB, inNovember, "23000"),
            record(3, sellerA, inNovember, "47000"),
            record(4, sellerB, inOctober, "59000"),
            record(5, sellerA, inOctober, "11000"),
            record(6, sellerB, inNovember, "13000"),
            record(7, sellerA, inNovember, "17000"),
            record(8, sellerB, inOctober, "19000"),
            record(9, sellerA, inOctober, "21000"),
        )
        val rule = SalariedRule(
            baseRate = CommissionRate.of(BigDecimal("2")),
            premiumRate = CommissionRate.of(BigDecimal("3")),
            lowTierCount = 1,
            lowTierRate = CommissionRate.of(BigDecimal("1")),
            premiumCountsTowardTier = false,
        )

        val ranks = MonthlySales.group(records, emptySet()).mapValues { (_, items) ->
            SalariedTierRanker.rank(items, rule).map { it.contractId to it.rank }
        }

        assertThat(ranks).isEqualTo(
            mapOf(
                SalesKey(sellerA, october) to listOf(id(5) to 1, id(9) to 2, id(1) to 3),
                SalesKey(sellerA, november) to listOf(id(7) to 1, id(3) to 2),
                SalesKey(sellerB, october) to listOf(id(8) to 1, id(4) to 2),
                SalesKey(sellerB, november) to listOf(id(6) to 1, id(2) to 2),
            ),
        )
    }

    @ParameterizedTest
    @CsvSource(
        "2026-10-31T15:00:00Z, 2026-11",
        "2026-10-31T14:59:59Z, 2026-10",
        "2026-11-01T00:00:00+09:00, 2026-11",
        "2026-10-31T23:59:59+09:00, 2026-10",
        "2026-12-31T15:00:00Z, 2027-01",
    )
    fun `체결 월은 서울 시각으로 정한다`(signedAt: String, month: YearMonth) {
        val result = MonthlySales.group(listOf(record(1, signedAt = signedAt)), emptySet())

        assertThat(result.keys).containsExactly(SalesKey(sellerA, month))
    }

    @Test
    fun `할증 목록에 있는 자치구만 할증이고 시군구 코드가 같아도 시도 코드가 다르면 할증이 아니다`() {
        val records = listOf(
            record(1, district = DistrictCode(sidoCode = "11", sigunguCode = "110")),
            record(2, district = DistrictCode(sidoCode = "26", sigunguCode = "110")),
            record(3, district = DistrictCode(sidoCode = "11", sigunguCode = "140")),
        )

        val result = MonthlySales.group(records, setOf(DistrictCode(sidoCode = "11", sigunguCode = "110")))

        val premiumById = result.getValue(SalesKey(sellerA, november)).associate { it.contractId to it.premiumDistrict }
        assertThat(premiumById).isEqualTo(mapOf(id(1) to true, id(2) to false, id(3) to false))
    }

    @Test
    fun `계약 ID, 체결 시각, 금액, 무상 여부는 그대로 옮긴다`() {
        val records = listOf(
            record(1, signedAt = "2026-11-02T01:30:00Z", amount = "11000.50"),
            record(2, signedAt = "2026-11-03T09:00:00+09:00", amount = "0", free = true),
        )

        val result = MonthlySales.group(records, emptySet())

        assertThat(result.getValue(SalesKey(sellerA, november))).containsExactlyInAnyOrder(
            SaleItem(id(1), OffsetDateTime.parse("2026-11-02T01:30:00Z"), BigDecimal("11000.50"), premiumDistrict = false, free = false),
            SaleItem(id(2), OffsetDateTime.parse("2026-11-03T09:00:00+09:00"), BigDecimal("0"), premiumDistrict = false, free = true),
        )
    }

    @Test
    fun `같은 묶음에 같은 계약이 두 번 들어오면 거절한다`() {
        assertDuplicateRejected(record(1), record(1))
    }

    @Test
    fun `같은 계약이 다른 판매자로 두 번 들어오면 거절한다`() {
        assertDuplicateRejected(record(1, sellerId = sellerA), record(1, sellerId = sellerB))
    }

    @Test
    fun `같은 계약이 다른 달로 두 번 들어오면 거절한다`() {
        assertDuplicateRejected(record(1, signedAt = inOctober), record(1, signedAt = inNovember))
    }

    @Test
    fun `음수 금액이 있으면 거절한다`() {
        val error = assertThrows<ServiceException> {
            MonthlySales.group(listOf(record(1), record(2, amount = "-1")), emptySet())
        }

        assertThat(error.result).isEqualTo(SettlementResult.INVALID_SALE_AMOUNT)
    }

    @Test
    fun `판매가 없으면 빈 맵을 돌려준다`() {
        assertThat(MonthlySales.group(emptyList(), setOf(district))).isEmpty()
    }

    private fun assertDuplicateRejected(vararg records: SaleRecord) {
        val error = assertThrows<ServiceException> { MonthlySales.group(records.toList(), emptySet()) }

        assertThat(error.result).isEqualTo(SettlementResult.DUPLICATE_SALE_CONTRACT)
    }
}
