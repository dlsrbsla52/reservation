package com.media.bus.stop.grade

import com.media.bus.common.exceptions.BusinessException
import com.media.bus.common.result.type.CommonResult
import com.media.bus.stop.entity.StopPriceTable
import com.media.bus.stop.grade.GradeTestDatabase.Companion.arsNo
import com.media.bus.stop.grade.GradeTestDatabase.Companion.gradeRow
import com.media.bus.stop.grade.GradeTestDatabase.Companion.standardId
import com.media.bus.stop.grade.dto.BookingStopView
import com.media.bus.stop.grade.dto.StopConfirmValue
import com.media.bus.stop.grade.entity.GradePriceTable
import com.media.bus.stop.grade.entity.ManagedStopTable
import com.media.bus.stop.grade.entity.enums.ManagedStopStatus
import com.media.bus.stop.grade.entity.enums.SalesGrade
import com.media.bus.stop.grade.entity.enums.UnitPriceSource
import com.media.bus.stop.grade.repository.GradePriceRepository
import com.media.bus.stop.grade.service.StopConfirmQueryService
import com.media.bus.stop.guard.StopCommandGuard
import com.media.bus.stop.region.entity.RegionEntity
import com.media.bus.stop.region.entity.RegionLevel
import com.media.bus.stop.region.repository.RegionRepository
import com.media.bus.stop.region.service.RegionService
import com.media.bus.stop.repository.StopPriceRepository
import com.media.bus.stop.repository.StopRepository
import com.media.bus.stop.service.StopService
import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.SchemaUtils
import org.jetbrains.exposed.v1.jdbc.deleteAll
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.update
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.junit.jupiter.api.assertThrows
import java.math.BigDecimal
import java.time.LocalDate
import java.util.*

/** 부킹 확정에 복사할 정류장 값(키·등급·지역·단가와 출처)과 부킹 화면에 붙일 값을 H2로 확인한다. 이름과 금액은 지어낸 값이다 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@DisplayName("부킹 확정용 정류장 값 조회")
class StopConfirmQuerySpecTest {

    private val db = GradeTestDatabase()
    private val service = StopConfirmQueryService(
        StopRepository(),
        StopPriceRepository(),
        GradePriceRepository(),
        db.queryService,
        RegionService(RegionRepository()),
    )
    private val stopService = StopService(StopRepository(), StopPriceRepository(), StopCommandGuard(StopRepository()))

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
    @DisplayName("정류장 키와 등급과 지역")
    inner class Identity {

        @Test
        fun `정류장마다 표준 ID와 번호와 이름을 옮기고 지금 등급과 상위부터 붙인 지역 이름을 준다`() {
            val first = db.saveStop(standardId(1), arsNo(1), "더미 첫째")
            val second = db.saveStop(standardId(2), arsNo(2), "더미 둘째")
            db.activatedTable(gradeRow(1, grade = "SSA"), gradeRow(2, grade = "B"))
            saveRegions()
            setRegion(first, "99010")

            val found = find(first, second)

            assertThat(found).containsExactlyInAnyOrderEntriesOf(
                mapOf(
                    first to StopConfirmValue(
                        stopId = first,
                        standardStopId = standardId(1),
                        arsNo = arsNo(1),
                        stopName = "더미 첫째",
                        grade = SalesGrade.SSA,
                        regionName = "더미도 더미시",
                        unitPrice = null,
                        unitPriceSource = null,
                    ),
                    second to StopConfirmValue(
                        stopId = second,
                        standardStopId = standardId(2),
                        arsNo = arsNo(2),
                        stopName = "더미 둘째",
                        grade = SalesGrade.B,
                        regionName = null,
                        unitPrice = null,
                        unitPriceSource = null,
                    ),
                ),
            )
        }

        @Test
        fun `번호가 없는 정류장은 번호가 null이다`() {
            val stop = db.saveStop(standardId(1), null, "더미 번호 없음")

            val value = find(stop).getValue(stop)

            assertThat(value.arsNo).isNull()
            assertThat(value.standardStopId to value.stopName).isEqualTo(standardId(1) to "더미 번호 없음")
        }
    }

    @Nested
    @DisplayName("단가와 출처")
    inner class UnitPrice {

        @Test
        fun `예외 단가가 있으면 등급별 단가보다 먼저 STOP_PRICE로 준다`() {
            val special = db.saveStop(standardId(1), arsNo(1))
            val plain = db.saveStop(standardId(2), arsNo(2))
            db.activatedTable(gradeRow(1, grade = "SA"), gradeRow(2, grade = "SA"))
            saveGradePrice(SalesGrade.SA, BASE.minusDays(10), "1000000")
            saveStopPrice(special, "777000")

            val found = find(special, plain)

            assertThat(found).containsOnlyKeys(special, plain)
            assertPrice(found[special], "777000", UnitPriceSource.STOP_PRICE)
            assertPrice(found[plain], "1000000", UnitPriceSource.GRADE_PRICE)
            assertThat(found.getValue(special).grade).isEqualTo(SalesGrade.SA)
        }

        @Test
        fun `기준일이 새 단가 시작일 전날이면 앞 단가를, 당일과 다음 날이면 새 단가를 GRADE_PRICE로 준다`() {
            val stop = db.saveStop(standardId(1), arsNo(1))
            db.activatedTable(gradeRow(1, grade = "SSA"))
            saveGradePrice(SalesGrade.SSA, BASE.minusMonths(3), "1000000")
            saveGradePrice(SalesGrade.SSA, BASE, "1100000")

            assertPrice(find(stop, baseDate = BASE.minusDays(1))[stop], "1000000", UnitPriceSource.GRADE_PRICE)
            assertPrice(find(stop, baseDate = BASE)[stop], "1100000", UnitPriceSource.GRADE_PRICE)
            assertPrice(find(stop, baseDate = BASE.plusDays(1))[stop], "1100000", UnitPriceSource.GRADE_PRICE)
        }

        @Test
        fun `정류장마다 자기 등급의 단가를 준다`() {
            val ssa = db.saveStop(standardId(1), arsNo(1))
            val b = db.saveStop(standardId(2), arsNo(2))
            db.activatedTable(gradeRow(1, grade = "SSA"), gradeRow(2, grade = "B"))
            saveGradePrice(SalesGrade.SSA, BASE, "2000000")
            saveGradePrice(SalesGrade.B, BASE, "500000")

            val found = find(ssa, b)

            assertPrice(found[ssa], "2000000", UnitPriceSource.GRADE_PRICE)
            assertPrice(found[b], "500000", UnitPriceSource.GRADE_PRICE)
        }

        @Test
        fun `기준일보다 앞선 단가가 없거나 단가가 없는 등급이면 단가와 출처가 null이다`() {
            val notStarted = db.saveStop(standardId(1), arsNo(1))
            val noPrice = db.saveStop(standardId(2), arsNo(2))
            db.activatedTable(gradeRow(1, grade = "SSA"), gradeRow(2, grade = "A"))
            saveGradePrice(SalesGrade.SSA, BASE.plusDays(1), "1100000")

            val found = find(notStarted, noPrice)

            assertThat(found).containsOnlyKeys(notStarted, noPrice)
            assertThat(found.getValue(notStarted).grade).isEqualTo(SalesGrade.SSA)
            assertThat(found.getValue(noPrice).grade).isEqualTo(SalesGrade.A)
            assertNoPrice(found[notStarted])
            assertNoPrice(found[noPrice])
        }

        @Test
        fun `새 등급표를 적용하면 새 등급과 그 등급의 단가를 준다`() {
            val stop = db.saveStop(standardId(1), arsNo(1))
            saveGradePrice(SalesGrade.SSA, BASE, "2000000")
            saveGradePrice(SalesGrade.B, BASE, "500000")
            db.activatedTable(gradeRow(1, grade = "SSA"))
            val before = find(stop)[stop]

            db.activatedTable(gradeRow(1, grade = "B"))

            val after = find(stop)[stop]
            assertThat(listOf(before?.grade, after?.grade)).containsExactly(SalesGrade.SSA, SalesGrade.B)
            assertPrice(before, "2000000", UnitPriceSource.GRADE_PRICE)
            assertPrice(after, "500000", UnitPriceSource.GRADE_PRICE)
        }
    }

    @Nested
    @DisplayName("등급이 없는 정류장")
    inner class Ungraded {

        @Test
        fun `관리 대상이 아닌 정류장도 예외 단가가 있으면 STOP_PRICE로 주고 없으면 단가 없이 맵에 있다`() {
            val priced = db.saveStop(standardId(1), arsNo(1))
            val unpriced = db.saveStop(standardId(2), arsNo(2))
            db.saveStop(standardId(3), arsNo(3))
            db.activatedTable(gradeRow(3))

            assertUngraded(priced, unpriced)
        }

        @Test
        fun `관리 대상이지만 등급표에 없는 정류장도 예외 단가가 있으면 STOP_PRICE로 주고 없으면 단가 없이 맵에 있다`() {
            val priced = db.saveStop(standardId(1), arsNo(1))
            val unpriced = db.saveStop(standardId(2), arsNo(2))
            db.saveStop(standardId(3), arsNo(3))
            db.activatedTable(gradeRow(3))
            db.saveManagedStop(priced)
            db.saveManagedStop(unpriced)

            assertUngraded(priced, unpriced)
        }

        @Test
        fun `등급표를 적용하기 전에도 예외 단가가 있으면 STOP_PRICE로 주고 없으면 단가 없이 맵에 있다`() {
            val priced = db.saveStop(standardId(1), arsNo(1))
            val unpriced = db.saveStop(standardId(2), arsNo(2))
            db.saveManagedStop(priced)
            db.saveManagedStop(unpriced)
            db.draftTable(listOf(gradeRow(1), gradeRow(2)))

            assertUngraded(priced, unpriced)
        }

        private fun assertUngraded(priced: UUID, unpriced: UUID) {
            SalesGrade.entries.forEach { saveGradePrice(it, BASE.minusDays(1), "1000000") }
            saveStopPrice(priced, "777000")

            val found = find(priced, unpriced)

            assertThat(found).containsOnlyKeys(priced, unpriced)
            assertThat(found.values.map { it.grade }).containsOnlyNulls()
            assertPrice(found[priced], "777000", UnitPriceSource.STOP_PRICE)
            assertNoPrice(found[unpriced])
        }
    }

    @Nested
    @DisplayName("입력 범위")
    inner class Input {

        @Test
        fun `없는 정류장은 맵에 없다`() {
            val stop = db.saveStop(standardId(1), arsNo(1))

            assertThat(find(stop, UUID.randomUUID())).containsOnlyKeys(stop)
        }

        @Test
        fun `빈 입력은 빈 맵이다`() {
            assertThat(find()).isEmpty()
        }

        @Test
        fun `200곳까지는 모두 주고 201곳이면 VALIDATION_FAIL이다`() {
            val stops = (1..MAX_STOPS).map { db.saveStop(standardId(it), arsNo(it)) }

            val found = find(*stops.toTypedArray())
            val error = assertThrows<BusinessException> { find(*stops.toTypedArray(), UUID.randomUUID()) }

            assertThat(found).containsOnlyKeys(stops)
            assertThat(error.result).isEqualTo(CommonResult.VALIDATION_FAIL)
        }
    }

    @Nested
    @DisplayName("부킹 목록과 상세에 붙일 값")
    inner class BookingStops {

        @Test
        fun `관리 중, 관리 중지, 등급 없음, 지역 없음, 관리 대상 아님, 없는 정류장마다 따로 조회한 값과 같다`() {
            val active = db.saveStop(standardId(1), arsNo(1), "더미 관리 중")
            val stopped = db.saveStop(standardId(2), arsNo(2), "더미 관리 중지")
            val ungraded = db.saveStop(standardId(3), arsNo(3), "더미 등급 없음")
            val regionless = db.saveStop(standardId(4), arsNo(4), "더미 지역 없음")
            val unmanaged = db.saveStop(standardId(5), arsNo(5), "더미 관리 대상 아님")
            db.activatedTable(gradeRow(1, grade = "SA"), gradeRow(2, grade = "B"), gradeRow(4, grade = "SSA"))
            db.changeManagedStatus(stopped, ManagedStopStatus.INACTIVE)
            db.saveManagedStop(ungraded)
            saveRegions()
            setRegion(active, "99010")
            setRegion(stopped, "99")
            setRegion(ungraded, "99010")
            val ids = listOf(active, stopped, ungraded, regionless, unmanaged, UUID.randomUUID())

            val found = findBookingStops(ids)

            assertThat(found.mapValues { (_, stop) -> Triple(stop.standardStopId, stop.grade, stop.regionName) })
                .containsExactlyInAnyOrderEntriesOf(
                    mapOf(
                        active to Triple(standardId(1), SalesGrade.SA, "더미도 더미시"),
                        stopped to Triple(standardId(2), SalesGrade.B, "더미도"),
                        ungraded to Triple(standardId(3), null, "더미도 더미시"),
                        regionless to Triple(standardId(4), SalesGrade.SSA, null),
                        unmanaged to Triple(standardId(5), null, null),
                    ),
                )
            assertThat(found).containsExactlyInAnyOrderEntriesOf(readSeparately(ids))
        }

        @Test
        fun `빈 입력은 빈 맵이다`() {
            assertThat(findBookingStops(emptyList())).isEmpty()
        }

        @Test
        fun `200곳까지는 모두 주고 201곳이면 VALIDATION_FAIL이다`() {
            val stops = (1..MAX_STOPS).map { db.saveStop(standardId(it), arsNo(it)) }

            val found = findBookingStops(stops)
            val error = assertThrows<BusinessException> { findBookingStops(stops + UUID.randomUUID()) }

            assertThat(found).containsOnlyKeys(stops)
            assertThat(error.result).isEqualTo(CommonResult.VALIDATION_FAIL)
        }

        private fun findBookingStops(ids: List<UUID>): Map<UUID, BookingStopView> = db.tx { service.findBookingStops(ids) }

        /** 정류장, 등급, 지역 이름을 저마다의 조회로 읽어 합친 값 */
        private fun readSeparately(ids: List<UUID>): Map<UUID, BookingStopView> = db.tx {
            val infos = db.queryService.findInfoByIds(ids)
            val regionNames = db.queryService.findPage(null, null, 0, 100).items.associate { it.stopId to it.regionName }

            stopService.getBusStopsByIds(ids).associate {
                it.id to BookingStopView(
                    standardStopId = it.stopId,
                    xCrd = it.xCrd,
                    yCrd = it.yCrd,
                    grade = infos[it.id]?.grade,
                    regionName = regionNames[it.id],
                )
            }
        }
    }

    private fun assertPrice(
        value: StopConfirmValue?,
        price: String,
        source: UnitPriceSource,
    ) {
        assertThat(value?.unitPrice).isEqualByComparingTo(price)
        assertThat(value?.unitPriceSource).isEqualTo(source)
    }

    private fun assertNoPrice(value: StopConfirmValue?) {
        assertThat(value).isNotNull
        assertThat(value?.unitPrice).isNull()
        assertThat(value?.unitPriceSource).isNull()
    }

    private fun find(vararg stops: UUID, baseDate: LocalDate = BASE): Map<UUID, StopConfirmValue> =
        db.tx { service.findConfirmValues(stops.toList(), baseDate) }

    private fun saveGradePrice(
        salesGrade: SalesGrade,
        startDate: LocalDate,
        price: String,
    ) = db.tx {
        GradePriceTable.insert {
            it[grade] = salesGrade
            it[effectiveFrom] = startDate
            it[monthlyPrice] = BigDecimal(price)
            it[createdBy] = db.adminId
        }
    }

    private fun saveStopPrice(stopPk: UUID, price: String) = db.tx {
        StopPriceTable.insert {
            it[stopId] = stopPk
            it[unitPrice] = BigDecimal(price)
            it[registeredById] = db.adminId
        }
    }

    private fun saveRegions() = db.tx {
        RegionEntity.create("99", "더미도", RegionLevel.SIDO, null, true)
        RegionEntity.create("99010", "더미시", RegionLevel.SIGUNGU, "99", true)
    }

    private fun setRegion(stopPk: UUID, code: String) = db.tx {
        ManagedStopTable.update({ ManagedStopTable.stopId eq stopPk }) { it[regionCode] = code }
    }

    private companion object {

        const val MAX_STOPS = 200
        val BASE: LocalDate = LocalDate.of(2030, 4, 1)
    }
}
