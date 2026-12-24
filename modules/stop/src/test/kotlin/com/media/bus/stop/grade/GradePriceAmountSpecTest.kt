package com.media.bus.stop.grade

import com.media.bus.common.exceptions.BusinessException
import com.media.bus.common.result.type.CommonResult
import com.media.bus.stop.grade.entity.GradePriceTable
import com.media.bus.stop.grade.entity.enums.SalesGrade
import com.media.bus.stop.grade.repository.GradePriceRepository
import com.media.bus.stop.grade.service.GradePriceService
import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.exposed.v1.jdbc.SchemaUtils
import org.jetbrains.exposed.v1.jdbc.deleteAll
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.junit.jupiter.api.assertThrows
import java.math.BigDecimal
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset

/** 등급별 단가가 받는 금액 범위를 H2로 확인한다. 금액은 지어낸 값이다 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@DisplayName("등급별 단가 금액")
class GradePriceAmountSpecTest {

    private val db = GradeTestDatabase()
    private val service = GradePriceService(
        gradePriceRepository = GradePriceRepository(),
        clock = Clock.fixed(Instant.parse("2030-03-15T03:00:00Z"), ZoneOffset.UTC),
    )

    init {
        db.tx { SchemaUtils.create(GradePriceTable) }
    }

    @BeforeEach
    fun clear() {
        db.tx { GradePriceTable.deleteAll() }
    }

    @Test
    fun `소수 자리가 0인 금액은 저장된다`() {
        create("1200000.00")

        assertThat(savedPrices()).containsExactly("1200000")
    }

    @Test
    fun `13자리 금액은 저장된다`() {
        create("9999999999999")

        assertThat(savedPrices()).containsExactly("9999999999999")
    }

    @Test
    fun `14자리와 0과 음수와 소수가 있는 금액은 VALIDATION_FAIL이고 저장하지 않는다`() {
        val invalid = listOf("10000000000000", "0", "-1000", "1000.5", "0.01")

        val errors = invalid.map { price -> assertThrows<BusinessException>("금액 $price") { create(price) } }

        assertThat(errors.map { it.result }).containsOnly(CommonResult.VALIDATION_FAIL)
        assertThat(savedPrices()).isEmpty()
    }

    private fun create(price: String) = db.tx { service.create(SalesGrade.SA, TODAY, BigDecimal(price), db.adminId) }

    private fun savedPrices(): List<String> = db.tx {
        GradePriceTable.selectAll().map { it[GradePriceTable.monthlyPrice].stripTrailingZeros().toPlainString() }
    }

    private companion object {

        val TODAY: LocalDate = LocalDate.of(2030, 3, 15)
    }
}
