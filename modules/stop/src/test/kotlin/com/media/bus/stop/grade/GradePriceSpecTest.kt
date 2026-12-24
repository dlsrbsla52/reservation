package com.media.bus.stop.grade

import com.media.bus.common.exceptions.BusinessException
import com.media.bus.common.result.type.CommonResult
import com.media.bus.stop.entity.StopPriceTable
import com.media.bus.stop.grade.GradeTestDatabase.Companion.arsNo
import com.media.bus.stop.grade.GradeTestDatabase.Companion.gradeRow
import com.media.bus.stop.grade.GradeTestDatabase.Companion.standardId
import com.media.bus.stop.grade.dto.GradePriceView
import com.media.bus.stop.grade.dto.StopConfirmValue
import com.media.bus.stop.grade.entity.GradePriceTable
import com.media.bus.stop.grade.entity.enums.GradePriceState
import com.media.bus.stop.grade.entity.enums.ManagedStopStatus
import com.media.bus.stop.grade.entity.enums.SalesGrade
import com.media.bus.stop.grade.entity.enums.UnitPriceSource
import com.media.bus.stop.grade.repository.GradePriceRepository
import com.media.bus.stop.grade.service.GradePriceService
import com.media.bus.stop.grade.service.StopConfirmQueryService
import com.media.bus.stop.region.repository.RegionRepository
import com.media.bus.stop.region.service.RegionService
import com.media.bus.stop.repository.StopPriceRepository
import com.media.bus.stop.repository.StopRepository
import com.media.bus.stop.result.StopResult
import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.exposed.v1.jdbc.SchemaUtils
import org.jetbrains.exposed.v1.jdbc.deleteAll
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.insertAndGetId
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.junit.jupiter.api.assertThrows
import org.springframework.http.HttpStatus
import java.math.BigDecimal
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.*

/** 등급별 단가의 등록·목록·삭제와 정류장 단가 조회 규칙을 H2로 확인한다. 시계는 UTC로 3월 14일 저녁이고 한국 날짜로는 3월 15일이다. 금액은 지어낸 값이다 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@DisplayName("등급별 단가")
class GradePriceSpecTest {

    private val db = GradeTestDatabase()
    private val utcEvening = Clock.fixed(Instant.parse("2030-03-14T15:30:00Z"), ZoneOffset.UTC)
    private val service = GradePriceService(GradePriceRepository(), utcEvening)
    private val confirmService = StopConfirmQueryService(
        StopRepository(),
        StopPriceRepository(),
        GradePriceRepository(),
        db.queryService,
        RegionService(RegionRepository()),
    )

    init {
        db.tx { SchemaUtils.create(StopPriceTable, GradePriceTable) }
    }

    @BeforeEach
    fun clear() {
        db.tx {
            GradePriceTable.deleteAll()
            StopPriceTable.deleteAll()
        }
        db.clear()
    }

    @Nested
    @DisplayName("등록")
    inner class Create {

        @Test
        fun `한국 날짜로 오늘 시작하는 단가를 등록하면 저장되고 적용 중으로 돌려준다`() {
            val created = create(SalesGrade.SA, TODAY, "1234000")

            assertThat(listOf(created.grade, created.effectiveFrom, created.state, created.createdBy))
                .containsExactly(SalesGrade.SA, TODAY, GradePriceState.CURRENT, db.adminId)
            assertThat(created.monthlyPrice).isEqualByComparingTo("1234000")
            assertThat(savedRows()).containsExactly(SavedRow(created.id, SalesGrade.SA, TODAY, BigDecimal("1234000.00")))
        }

        @Test
        fun `내일 시작하는 단가는 적용 예정으로 돌려준다`() {
            val created = create(SalesGrade.B, TODAY.plusDays(1), "1000")

            assertThat(created.state).isEqualTo(GradePriceState.SCHEDULED)
            assertThat(savedRows().map { it.id }).containsExactly(created.id)
        }

        @Test
        fun `한국 날짜로 어제 시작하는 단가는 400 00260이고 저장하지 않는다`() {
            val error = assertThrows<BusinessException> { create(SalesGrade.A, TODAY.minusDays(1), "1000") }

            assertThat(error.result).isEqualTo(CommonResult.VALIDATION_FAIL)
            assertThat(error.httpStatus).isEqualTo(HttpStatus.BAD_REQUEST)
            assertThat(savedRows()).isEmpty()
        }

        @Test
        fun `0원과 음수와 소수점 아래가 있는 금액은 400 00260이고 저장하지 않는다`() {
            val invalid = listOf("0", "-1000", "1000.5", "0.01")

            val errors = invalid.mapIndexed { index, price ->
                assertThrows<BusinessException> { create(SalesGrade.A, TODAY.plusDays(index.toLong()), price) }
            }

            assertThat(errors.map { it.result }).hasSize(invalid.size).containsOnly(CommonResult.VALIDATION_FAIL)
            assertThat(errors.map { it.httpStatus }).containsOnly(HttpStatus.BAD_REQUEST)
            assertThat(savedRows()).isEmpty()
        }

        @Test
        fun `1원은 등록된다`() {
            val created = create(SalesGrade.A, TODAY, "1")

            assertThat(created.monthlyPrice).isEqualByComparingTo("1")
            assertThat(savedRows()).hasSize(1)
        }

        @Test
        fun `같은 등급과 시작일을 다시 등록하면 409 S0028이고 처음 값이 남는다`() {
            val first = create(SalesGrade.SSA, TODAY.plusDays(7), "2000000")

            val error = assertThrows<BusinessException> { create(SalesGrade.SSA, TODAY.plusDays(7), "2100000") }

            assertThat(error.result).isEqualTo(StopResult.GRADE_PRICE_DUPLICATED)
            assertThat(error.httpStatus).isEqualTo(HttpStatus.CONFLICT)
            assertThat(savedRows()).containsExactly(SavedRow(first.id, SalesGrade.SSA, TODAY.plusDays(7), BigDecimal("2000000.00")))
        }

        @Test
        fun `시작일이 같아도 등급이 다르거나 등급이 같아도 시작일이 다르면 따로 등록된다`() {
            create(SalesGrade.SSA, TODAY.plusDays(7), "2000000")
            create(SalesGrade.SA, TODAY.plusDays(7), "1500000")
            create(SalesGrade.SSA, TODAY.plusDays(8), "2100000")

            assertThat(savedRows().map { it.grade to it.effectiveFrom }).containsExactlyInAnyOrder(
                SalesGrade.SSA to TODAY.plusDays(7),
                SalesGrade.SA to TODAY.plusDays(7),
                SalesGrade.SSA to TODAY.plusDays(8),
            )
        }
    }

    @Nested
    @DisplayName("목록")
    inner class FindAll {

        @Test
        fun `등급마다 오늘 적용 중인 것 하나와 앞으로 적용될 것과 지난 것을 나눠 준다`() {
            val ssaOld = savePrice(SalesGrade.SSA, LocalDate.of(2029, 12, 1), "1900000")
            val ssaCurrent = savePrice(SalesGrade.SSA, LocalDate.of(2030, 3, 1), "2000000")
            val ssaNext = savePrice(SalesGrade.SSA, LocalDate.of(2030, 4, 1), "2100000")
            val ssaLater = savePrice(SalesGrade.SSA, LocalDate.of(2030, 5, 1), "2200000")
            val saYesterday = savePrice(SalesGrade.SA, TODAY.minusDays(1), "1400000")
            val saToday = savePrice(SalesGrade.SA, TODAY, "1500000")
            val aTomorrow = savePrice(SalesGrade.A, TODAY.plusDays(1), "800000")
            val bOnly = savePrice(SalesGrade.B, LocalDate.of(2030, 2, 1), "500000")

            val found = db.tx { service.findAll() }

            assertThat(found.associate { it.id to (it.grade to it.state) }).containsExactlyInAnyOrderEntriesOf(
                mapOf(
                    ssaOld to (SalesGrade.SSA to GradePriceState.SUPERSEDED),
                    ssaCurrent to (SalesGrade.SSA to GradePriceState.CURRENT),
                    ssaNext to (SalesGrade.SSA to GradePriceState.SCHEDULED),
                    ssaLater to (SalesGrade.SSA to GradePriceState.SCHEDULED),
                    saYesterday to (SalesGrade.SA to GradePriceState.SUPERSEDED),
                    saToday to (SalesGrade.SA to GradePriceState.CURRENT),
                    aTomorrow to (SalesGrade.A to GradePriceState.SCHEDULED),
                    bOnly to (SalesGrade.B to GradePriceState.CURRENT),
                ),
            )
            val current = found.single { it.id == ssaCurrent }
            assertThat(current.effectiveFrom).isEqualTo(LocalDate.of(2030, 3, 1))
            assertThat(current.monthlyPrice).isEqualByComparingTo("2000000")
            assertThat(current.createdBy).isEqualTo(db.adminId)
        }
    }

    @Nested
    @DisplayName("삭제")
    inner class Delete {

        @Test
        fun `한국 날짜로 오늘이나 앞날에 시작하는 단가는 지우고 지운 값을 돌려준다`() {
            val today = savePrice(SalesGrade.A, TODAY, "800000")
            val tomorrow = savePrice(SalesGrade.A, TODAY.plusDays(1), "810000")
            val kept = savePrice(SalesGrade.B, TODAY.plusDays(1), "500000")

            val deleted = listOf(today, tomorrow).map { id -> db.tx { service.delete(id) } }

            assertThat(deleted.map { Triple(it.id, it.grade, it.effectiveFrom) }).containsExactly(
                Triple(today, SalesGrade.A, TODAY),
                Triple(tomorrow, SalesGrade.A, TODAY.plusDays(1)),
            )
            assertThat(deleted.first().monthlyPrice).isEqualByComparingTo("800000")
            assertThat(savedRows().map { it.id }).containsExactly(kept)
        }

        @Test
        fun `한국 날짜로 어제나 그 전에 시작한 단가는 409 S0029이고 지우지 않는다`() {
            val started =
                listOf(savePrice(SalesGrade.A, TODAY.minusDays(1), "800000"), savePrice(SalesGrade.A, LocalDate.of(2029, 12, 1), "700000"))

            val errors = started.map { id -> assertThrows<BusinessException> { db.tx { service.delete(id) } } }

            assertThat(errors.map { it.result }).containsOnly(StopResult.GRADE_PRICE_ALREADY_STARTED)
            assertThat(errors.map { it.httpStatus }).containsOnly(HttpStatus.CONFLICT)
            assertThat(savedRows().map { it.id }).containsExactlyInAnyOrderElementsOf(started)
        }

        @Test
        fun `없는 단가는 404 S0030이다`() {
            val error = assertThrows<BusinessException> { db.tx { service.delete(UUID.randomUUID()) } }

            assertThat(error.result).isEqualTo(StopResult.GRADE_PRICE_NOT_FOUND)
            assertThat(error.httpStatus).isEqualTo(HttpStatus.NOT_FOUND)
        }

        @Test
        fun `지운 뒤에는 같은 등급과 시작일로 다시 등록된다`() {
            val first = create(SalesGrade.SA, TODAY, "1500000")
            db.tx { service.delete(first.id) }

            val again = create(SalesGrade.SA, TODAY, "1600000")

            assertThat(savedRows()).containsExactly(SavedRow(again.id, SalesGrade.SA, TODAY, BigDecimal("1600000.00")))
        }
    }

    @Nested
    @DisplayName("정류장 단가 조회")
    inner class FindUnitPrices {

        @Test
        fun `기준일이 새 단가 시작일의 전날이면 앞 단가를, 당일과 그 뒤에는 새 단가를 등급별 단가로 준다`() {
            val stop = gradedStops().getValue(SSA_STOP)
            savePrice(SalesGrade.SSA, LocalDate.of(2030, 1, 1), "1000000")
            savePrice(SalesGrade.SSA, LocalDate.of(2030, 4, 1), "1100000")

            val prices = listOf(LocalDate.of(2030, 3, 31), LocalDate.of(2030, 4, 1), LocalDate.of(2030, 4, 2))
                .map { date -> confirmValues(listOf(stop), date).getValue(stop) }

            assertThat(prices.map { it.stopId to it.unitPriceSource }).containsOnly(stop to UnitPriceSource.GRADE_PRICE)
            assertThat(prices.map { it.unitPrice?.stripTrailingZeros()?.toPlainString() }).containsExactly("1000000", "1100000", "1100000")
        }

        @Test
        fun `기준일보다 앞선 단가가 하나도 없는 등급의 정류장은 단가와 출처가 비어 있다`() {
            val stop = gradedStops().getValue(SSA_STOP)
            savePrice(SalesGrade.SSA, LocalDate.of(2030, 4, 1), "1100000")

            val found = confirmValues(listOf(stop), LocalDate.of(2030, 3, 31))

            assertThat(found.mapValues { it.value.unitPrice to it.value.unitPriceSource }).isEqualTo(mapOf(stop to (null to null)))
        }

        @Test
        fun `예외 단가가 있는 정류장은 등급별 단가보다 예외 단가를 먼저 준다`() {
            val stops = gradedStops()
            savePrice(SalesGrade.SSA, LocalDate.of(2030, 1, 1), "1000000")
            saveStopPrice(stops.getValue(EXCEPTION_STOP), "777000")

            val found = confirmValues(listOf(stops.getValue(SSA_STOP), stops.getValue(EXCEPTION_STOP)), LocalDate.of(2030, 3, 31))

            assertThat(found.mapValues { it.value.unitPriceSource }).containsExactlyInAnyOrderEntriesOf(
                mapOf(stops.getValue(SSA_STOP) to UnitPriceSource.GRADE_PRICE, stops.getValue(EXCEPTION_STOP) to UnitPriceSource.STOP_PRICE),
            )
            assertThat(found.getValue(stops.getValue(EXCEPTION_STOP)).unitPrice).isEqualByComparingTo("777000")
            assertThat(found.getValue(stops.getValue(SSA_STOP)).unitPrice).isEqualByComparingTo("1000000")
            assertThat(found.getValue(stops.getValue(EXCEPTION_STOP)).stopId).isEqualTo(stops.getValue(EXCEPTION_STOP))
        }

        @Test
        fun `등급이 없는 정류장과 단가가 없는 등급의 정류장은 단가가 비고 없는 정류장은 맵에 없다`() {
            val stops = gradedStops()
            savePrice(SalesGrade.SSA, LocalDate.of(2030, 1, 1), "1000000")
            savePrice(SalesGrade.B, LocalDate.of(2030, 1, 1), "500000")
            val asked =
                listOf(
                    stops.getValue(SSA_STOP),
                    stops.getValue(A_STOP),
                    stops.getValue(UNGRADED_STOP),
                    stops.getValue(B_STOP),
                    UUID.randomUUID(),
                )

            val found = confirmValues(asked, LocalDate.of(2030, 3, 31))

            assertThat(found.mapValues { it.value.unitPriceSource }).isEqualTo(
                mapOf(
                    stops.getValue(SSA_STOP) to UnitPriceSource.GRADE_PRICE,
                    stops.getValue(A_STOP) to null,
                    stops.getValue(UNGRADED_STOP) to null,
                    stops.getValue(B_STOP) to UnitPriceSource.GRADE_PRICE,
                ),
            )
            assertThat(found.filterValues { it.unitPrice != null }.keys)
                .containsExactlyInAnyOrder(stops.getValue(SSA_STOP), stops.getValue(B_STOP))
            assertThat(found.getValue(stops.getValue(B_STOP)).unitPrice).isEqualByComparingTo("500000")
        }

        @Test
        fun `같은 정류장을 여러 번 물어도 한 곳으로 센다`() {
            val stop = gradedStops().getValue(SSA_STOP)

            assertThat(confirmValues(List(201) { stop }, TODAY)).containsOnlyKeys(stop)
        }

        @Test
        fun `관리를 멈춘 정류장도 지금 등급과 그 등급의 단가를 준다`() {
            val stop = gradedStops().getValue(SSA_STOP)
            savePrice(SalesGrade.SSA, LocalDate.of(2030, 1, 1), "1000000")
            db.changeManagedStatus(stop, ManagedStopStatus.INACTIVE)

            val found = confirmValues(listOf(stop), TODAY).getValue(stop)

            assertThat(found.grade to found.unitPriceSource).isEqualTo(SalesGrade.SSA to UnitPriceSource.GRADE_PRICE)
            assertThat(found.unitPrice).isEqualByComparingTo("1000000")
        }

        private fun confirmValues(stops: List<UUID>, baseDate: LocalDate): Map<UUID, StopConfirmValue> =
            db.tx { confirmService.findConfirmValues(stops, baseDate) }

        /** 줄 번호로 지어낸 정류장 다섯을 저장하고 UNGRADED_STOP을 뺀 넷에 등급을 매긴 등급표를 적용한다. 줄 번호 → 정류장 PK */
        private fun gradedStops(): Map<Int, UUID> {
            val stops = listOf(SSA_STOP, EXCEPTION_STOP, A_STOP, UNGRADED_STOP, B_STOP).associateWith { db.saveStop(standardId(it), arsNo(it)) }
            db.activatedTable(
                gradeRow(SSA_STOP, grade = "SSA"),
                gradeRow(EXCEPTION_STOP, grade = "SSA"),
                gradeRow(A_STOP, grade = "A"),
                gradeRow(B_STOP, grade = "B"),
            )

            return stops
        }
    }

    private data class SavedRow(
        val id: UUID,
        val grade: SalesGrade,
        val effectiveFrom: LocalDate,
        val monthlyPrice: BigDecimal,
    )

    private fun create(
        grade: SalesGrade,
        effectiveFrom: LocalDate,
        price: String,
    ): GradePriceView = db.tx { service.create(grade, effectiveFrom, BigDecimal(price), db.adminId) }

    /** 서비스를 거치지 않고 단가를 저장한다. 지난 시작일을 만들 때 쓴다 */
    private fun savePrice(
        grade: SalesGrade,
        effectiveFrom: LocalDate,
        price: String,
    ): UUID = db.tx {
        GradePriceTable.insertAndGetId {
            it[GradePriceTable.grade] = grade
            it[GradePriceTable.effectiveFrom] = effectiveFrom
            it[monthlyPrice] = BigDecimal(price)
            it[createdBy] = db.adminId
        }.value
    }

    private fun saveStopPrice(stopPk: UUID, price: String) = db.tx {
        StopPriceTable.insert {
            it[stopId] = stopPk
            it[unitPrice] = BigDecimal(price)
            it[registeredById] = db.adminId
        }
    }

    private fun savedRows(): List<SavedRow> = db.tx {
        GradePriceTable.selectAll().map {
            SavedRow(
                it[GradePriceTable.id].value,
                it[GradePriceTable.grade],
                it[GradePriceTable.effectiveFrom],
                it[GradePriceTable.monthlyPrice].setScale(2),
            )
        }
    }

    private companion object {

        val TODAY: LocalDate = LocalDate.of(2030, 3, 15)
        const val SSA_STOP = 1
        const val EXCEPTION_STOP = 2
        const val A_STOP = 3
        const val UNGRADED_STOP = 4
        const val B_STOP = 5
    }
}
