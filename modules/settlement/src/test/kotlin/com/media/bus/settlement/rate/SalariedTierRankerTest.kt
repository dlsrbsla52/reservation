package com.media.bus.settlement.rate

import com.media.bus.common.exceptions.ServiceException
import com.media.bus.settlement.result.SettlementResult
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.ValueSource
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.OffsetDateTime
import java.util.*
import kotlin.random.Random

@DisplayName("급여형 순위·요율 결정")
class SalariedTierRankerTest {

    private val dummyLowTierRate = rateOf("1")
    private val dummyBaseRate = rateOf("2")
    private val dummyPremiumRate = rateOf("3")
    private val dummyLowTierCount = 3
    private val monthStart = OffsetDateTime.parse("2026-11-02T09:00:00+09:00")

    private val monthSales = listOf(
        "11000", "11000", "11000", "11000", "23000", "31000", "31000", "47000", "59000", "73000",
    ).mapIndexed { index, amount -> sale(index + 1, amount) }

    private fun rateOf(percent: String): CommissionRate = CommissionRate.of(BigDecimal(percent))

    private fun rule(
        lowTierCount: Int = dummyLowTierCount,
        premiumCountsTowardTier: Boolean = false,
        lowTierRate: CommissionRate = dummyLowTierRate,
        baseRate: CommissionRate = dummyBaseRate,
        premiumRate: CommissionRate = dummyPremiumRate,
    ) = SalariedRule(
        baseRate = baseRate,
        premiumRate = premiumRate,
        lowTierCount = lowTierCount,
        lowTierRate = lowTierRate,
        premiumCountsTowardTier = premiumCountsTowardTier,
    )

    private fun id(n: Int): UUID = UUID.fromString("00000000-0000-7000-8000-%012d".format(n))

    private fun sale(
        n: Int,
        amount: String,
        signedMinute: Long = n.toLong(),
        premium: Boolean = false,
        free: Boolean = false,
    ) = SaleItem(id(n), monthStart.plusMinutes(signedMinute), BigDecimal(amount), premium, free)

    private fun List<AppliedRate>.of(n: Int): AppliedRate = single { it.contractId == id(n) }

    @ParameterizedTest
    @CsvSource(
        "1, 11000, 1, LOW_TIER",
        "2, 11000, 1, LOW_TIER",
        "3, 11000, 1, LOW_TIER",
        "4, 11000, 2, BASE",
        "5, 23000, 2, BASE",
        "6, 31000, 2, BASE",
        "7, 31000, 2, BASE",
        "8, 47000, 2, BASE",
        "9, 59000, 2, BASE",
        "10, 73000, 2, BASE",
    )
    fun `더미 판매 10건은 금액이 낮은 3건이 하위 요율이고 나머지가 기본 요율이다`(
        rank: Int,
        amount: String,
        rate: String,
        basis: RateBasis,
    ) {
        val result = SalariedTierRanker.rank(monthSales, rule())

        val applied = result[rank - 1]
        val item = monthSales.single { it.contractId == applied.contractId }
        assertThat(applied.rank).isEqualTo(rank)
        assertThat(item.monthlyAmount).isEqualByComparingTo(amount)
        assertThat(applied.rate.percent).isEqualByComparingTo(rate)
        assertThat(applied.basis).isEqualTo(basis)
    }

    @Test
    fun `더미 판매 10건의 월 금액에 요율을 곱한 합계는 5830원이다`() {
        val result = SalariedTierRanker.rank(monthSales, rule())

        val total = result.sumOf { applied ->
            val item = monthSales.single { it.contractId == applied.contractId }
            CommissionAmount.of(item.monthlyAmount, applied.rate, RoundingMode.DOWN)
        }

        assertThat(total).isEqualByComparingTo("5830")
    }

    @ParameterizedTest
    @CsvSource("0, 0, 0", "2, 2, 0", "3, 3, 0", "4, 3, 1")
    fun `판매 수가 하위 구간 개수 이하이면 모두 하위 요율이고 넘는 만큼 기본 요율이다`(
        saleCount: Int,
        lowTier: Int,
        base: Int,
    ) {
        val result = SalariedTierRanker.rank(monthSales.take(saleCount), rule())

        assertThat(result).hasSize(saleCount)
        assertThat(result.take(lowTier)).allMatch { it.basis == RateBasis.LOW_TIER && it.rate == dummyLowTierRate }
        assertThat(result.drop(lowTier)).hasSize(base).allMatch { it.basis == RateBasis.BASE && it.rate == dummyBaseRate }
    }

    @ParameterizedTest
    @CsvSource("0, 0", "1, 1", "3, 3", "10, 10", "11, 10")
    fun `하위 구간 개수만큼 금액이 낮은 판매에 하위 요율을 준다`(lowTierCount: Int, lowTier: Int) {
        val result = SalariedTierRanker.rank(monthSales, rule(lowTierCount = lowTierCount))

        assertThat(result.count { it.basis == RateBasis.LOW_TIER }).isEqualTo(lowTier)
        assertThat(result.take(lowTier)).allMatch { it.basis == RateBasis.LOW_TIER }
        assertThat(result.drop(lowTier)).allMatch { it.basis == RateBasis.BASE }
    }

    @Test
    fun `금액이 같으면 체결 시각이 이른 계약이 앞에 선다`() {
        val items = (1..5).map { sale(it, "11000", signedMinute = 60L - it * 10) }

        val result = SalariedTierRanker.rank(items, rule())

        assertThat(result.map { it.contractId }).containsExactly(id(5), id(4), id(3), id(2), id(1))
        assertThat(result.of(1).basis).isEqualTo(RateBasis.BASE)
        assertThat(result.of(1).rank).isEqualTo(5)
    }

    @Test
    fun `금액과 체결 시각이 같으면 계약 ID 순으로 선다`() {
        val items = listOf(5, 3, 1, 4, 2).map { sale(it, "11000", signedMinute = 0) }

        val result = SalariedTierRanker.rank(items, rule())

        assertThat(result.map { it.contractId }).containsExactly(id(1), id(2), id(3), id(4), id(5))
        assertThat(result.of(5).basis).isEqualTo(RateBasis.BASE)
    }

    @Test
    fun `오프셋만 다르고 같은 순간에 체결한 판매는 동점이라 계약 ID 순으로 선다`() {
        val seoul = SaleItem(id(1), OffsetDateTime.parse("2026-11-02T09:00:00+09:00"), BigDecimal("11000"), false, false)
        val utc = SaleItem(id(2), OffsetDateTime.parse("2026-11-02T00:00:00Z"), BigDecimal("11000"), false, false)

        val result = SalariedTierRanker.rank(listOf(utc, seoul), rule(lowTierCount = 1))

        assertThat(result.map { it.contractId }).containsExactly(id(1), id(2))
    }

    @Test
    fun `계약 ID는 부호 없는 바이트 순서인 문자열 순서로 비교한다`() {
        val high = UUID.fromString("f0000000-0000-7000-8000-000000000001")
        val low = UUID.fromString("00000000-0000-7000-8000-000000000001")
        val items = listOf(high, low).map { SaleItem(it, monthStart, BigDecimal("11000"), premiumDistrict = false, free = false) }

        val result = SalariedTierRanker.rank(items, rule(lowTierCount = 1))

        assertThat(result.map { it.contractId }).containsExactly(low, high)
    }

    @ParameterizedTest
    @CsvSource("11000.00, 11000", "11000, 11000.00")
    fun `소수 자릿수만 다른 금액은 동점이라 체결 시각으로 순서를 정한다`(earlierAmount: String, laterAmount: String) {
        val earlier = sale(2, earlierAmount, signedMinute = 10)
        val later = sale(1, laterAmount, signedMinute = 20)

        val result = SalariedTierRanker.rank(listOf(later, earlier), rule(lowTierCount = 1))

        assertThat(result.map { it.contractId }).containsExactly(id(2), id(1))
        assertThat(result.of(2).basis).isEqualTo(RateBasis.LOW_TIER)
        assertThat(result.of(1).basis).isEqualTo(RateBasis.BASE)
    }

    @Test
    fun `할증 자치구 판매는 기본 설정에서 할증 요율을 받고 순위와 하위 구간 개수에서 빠진다`() {
        val premium = sale(11, "11000", signedMinute = 0, premium = true)

        val result = SalariedTierRanker.rank(monthSales + premium, rule())

        assertThat(result.of(11).rate.percent).isEqualByComparingTo(dummyPremiumRate.percent)
        assertThat(result.of(11).basis).isEqualTo(RateBasis.PREMIUM)
        assertThat(result.of(11).rank).isNull()
        assertThat(result.dropLast(1)).isEqualTo(SalariedTierRanker.rank(monthSales, rule()))
    }

    @Test
    fun `할증 자치구를 순위에 넣는 설정이면 할증 판매가 하위 구간 자리를 차지한다`() {
        val premium = sale(11, "11000", signedMinute = 0, premium = true)

        val result = SalariedTierRanker.rank(monthSales + premium, rule(premiumCountsTowardTier = true))

        assertThat(result.of(11).rank).isEqualTo(1)
        assertThat(result.of(11).basis).isEqualTo(RateBasis.PREMIUM)
        assertThat(result.of(11).rate.percent).isEqualByComparingTo(dummyPremiumRate.percent)
        assertThat((1..2).map { result.of(it).basis }).containsOnly(RateBasis.LOW_TIER)
        assertThat(result.of(3).basis).isEqualTo(RateBasis.BASE)
        assertThat(result.of(3).rank).isEqualTo(4)
        assertThat(result.map { it.rank }).containsExactlyElementsOf(1..11)
    }

    @ParameterizedTest
    @CsvSource("0, false", "11000, false", "0, true")
    fun `무상 정류장은 0%이고 순위와 하위 구간 개수에서 빠져 수수료가 0원이다`(amount: String, premium: Boolean) {
        val free = sale(11, amount, signedMinute = 0, premium = premium, free = true)

        val result = SalariedTierRanker.rank(monthSales + free, rule(premiumCountsTowardTier = true))

        assertThat(result.of(11).rate.percent).isEqualByComparingTo("0")
        assertThat(result.of(11).basis).isEqualTo(RateBasis.FREE)
        assertThat(result.of(11).rank).isNull()
        assertThat(CommissionAmount.of(free.monthlyAmount, result.of(11).rate, RoundingMode.DOWN)).isEqualByComparingTo("0")
        assertThat(result.dropLast(1)).isEqualTo(SalariedTierRanker.rank(monthSales, rule(premiumCountsTowardTier = true)))
    }

    @ParameterizedTest
    @ValueSource(ints = [1, 2, 3, 4, 5])
    fun `입력 순서를 섞어도 결과가 같다`(seed: Int) {
        val items = monthSales +
            sale(11, "11000", signedMinute = 0, premium = true) +
            sale(12, "0", signedMinute = 0, free = true)

        for (salariedRule in listOf(rule(), rule(premiumCountsTowardTier = true))) {
            assertThat(SalariedTierRanker.rank(items.shuffled(Random(seed)), salariedRule))
                .isEqualTo(SalariedTierRanker.rank(items, salariedRule))
        }
    }

    @ParameterizedTest
    @ValueSource(ints = [1, 2, 3, 4, 5])
    fun `순위 밖 할증 판매는 순위 뒤에, 무상 정류장은 그 뒤에 묶음마다 금액이 낮은 순으로 선다`(seed: Int) {
        val items = monthSales +
            sale(11, "23000", premium = true) +
            sale(12, "11000", premium = true) +
            sale(13, "5000", free = true) +
            sale(14, "0", free = true)

        val result = SalariedTierRanker.rank(items.shuffled(Random(seed)), rule())

        assertThat(result.map { it.contractId }).containsExactlyElementsOf(((1..10) + listOf(12, 11, 14, 13)).map { id(it) })
    }

    @Test
    fun `요율의 소수 자릿수가 달라도 결과 객체가 같고 요율은 소수 둘째 자리로 맞춘다`() {
        val items = monthSales +
            sale(11, "11000", signedMinute = 0, premium = true) +
            sale(12, "0", signedMinute = 0, free = true)
        val scaled = rule(lowTierRate = rateOf("1.0"), baseRate = rateOf("2.00"), premiumRate = rateOf("3.000"))

        val result = SalariedTierRanker.rank(items, rule())

        assertThat(SalariedTierRanker.rank(items, scaled)).isEqualTo(result)
        assertThat(result.map { it.rate.percent.scale() }).containsOnly(2)
    }

    @Test
    fun `같은 계약이 두 번 들어오면 거절한다`() {
        val ex = assertThrows<ServiceException> {
            SalariedTierRanker.rank(listOf(sale(1, "11000"), sale(1, "23000")), rule())
        }

        assertThat(ex.result).isEqualTo(SettlementResult.DUPLICATE_SALE_CONTRACT)
    }

    @Test
    fun `월 금액이 음수인 판매는 거절한다`() {
        val ex = assertThrows<ServiceException> { sale(1, "-1") }

        assertThat(ex.result).isEqualTo(SettlementResult.INVALID_SALE_AMOUNT)
    }

    @Test
    fun `하위 구간 개수가 음수인 요율표는 거절한다`() {
        val ex = assertThrows<ServiceException> { rule(lowTierCount = -1) }

        assertThat(ex.result).isEqualTo(SettlementResult.INVALID_LOW_TIER_COUNT)
    }

    @ParameterizedTest
    @ValueSource(strings = ["-0.01", "100.01"])
    fun `급여형 요율표의 요율 중 하나라도 0 이상 100 이하가 아니면 거절한다`(rate: String) {
        val errors = listOf(
            assertThrows<ServiceException> { rule(lowTierRate = rateOf(rate)) },
            assertThrows<ServiceException> { rule(baseRate = rateOf(rate)) },
            assertThrows<ServiceException> { rule(premiumRate = rateOf(rate)) },
        )

        assertThat(errors.map { it.result }).containsOnly(SettlementResult.INVALID_COMMISSION_RATE)
    }
}
