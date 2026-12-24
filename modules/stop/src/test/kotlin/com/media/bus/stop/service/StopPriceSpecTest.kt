package com.media.bus.stop.service

import com.media.bus.common.exceptions.BusinessException
import com.media.bus.common.result.type.CommonResult
import com.media.bus.stop.entity.StopPriceHistoryTable
import com.media.bus.stop.entity.StopPriceTable
import com.media.bus.stop.entity.enums.StopPriceChangeType
import com.media.bus.stop.grade.GradeTestDatabase
import com.media.bus.stop.grade.GradeTestDatabase.Companion.arsNo
import com.media.bus.stop.grade.GradeTestDatabase.Companion.standardId
import com.media.bus.stop.guard.StopPriceCommandGuard
import com.media.bus.stop.repository.StopPriceRepository
import com.media.bus.stop.repository.StopRepository
import com.media.bus.stop.result.StopResult
import io.mockk.justRun
import io.mockk.spyk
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
import java.util.*

/** 정류장별 단가의 등록·수정·삭제가 단가와 이력에 남기는 값을 H2로 확인한다. 금액은 지어낸 값이다 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@DisplayName("정류장별 단가 저장")
class StopPriceSpecTest {

    private val db = GradeTestDatabase()
    private val service = StopPriceService(StopPriceRepository(), StopPriceCommandGuard(StopRepository(), StopPriceRepository()))
    private val creatorId = UUID.randomUUID()
    private val editorId = UUID.randomUUID()

    init {
        db.tx { SchemaUtils.create(StopPriceTable, StopPriceHistoryTable) }
    }

    @BeforeEach
    fun clear() {
        db.tx {
            StopPriceHistoryTable.deleteAll()
            StopPriceTable.deleteAll()
        }
        db.clear()
    }

    @Test
    fun `등록하면 단가와 이전 값이 없는 CREATE 이력이 저장된다`() {
        val stop = saveStop()

        create(stop, "1200000")

        assertThat(prices()).containsExactlyEntriesOf(mapOf(stop to "1200000"))
        assertThat(histories()).containsExactly(History(stop, StopPriceChangeType.CREATE, null, "1200000", creatorId))
    }

    @Test
    fun `수정하면 단가가 바뀌고 이전 값과 새 값이 UPDATE 이력에 남는다`() {
        val stop = saveStop()
        create(stop, "1200000")

        update(stop, "1300000")

        assertThat(prices()).containsExactlyEntriesOf(mapOf(stop to "1300000"))
        assertThat(histories()).containsExactlyInAnyOrder(
            History(stop, StopPriceChangeType.CREATE, null, "1200000", creatorId),
            History(stop, StopPriceChangeType.UPDATE, "1200000", "1300000", editorId),
        )
    }

    @Test
    fun `삭제하면 단가가 없어지고 새 값이 없는 DELETE 이력이 남는다`() {
        val stop = saveStop()
        create(stop, "1200000")

        delete(stop)

        assertThat(prices()).isEmpty()
        assertThat(histories()).containsExactlyInAnyOrder(
            History(stop, StopPriceChangeType.CREATE, null, "1200000", creatorId),
            History(stop, StopPriceChangeType.DELETE, "1200000", null, editorId),
        )
    }

    @Test
    fun `없는 정류소에 등록하면 STOP_NOT_FOUND이고 저장하지 않는다`() {
        val error = assertThrows<BusinessException> { create(UUID.randomUUID(), "1200000") }

        assertThat(error.result).isEqualTo(StopResult.STOP_NOT_FOUND)
        assertThat(prices()).isEmpty()
        assertThat(histories()).isEmpty()
    }

    @Test
    fun `이미 단가가 있는 정류소에 등록하면 STOP_PRICE_ALREADY_EXISTS이고 저장된 값 그대로다`() {
        val stop = saveStop()
        create(stop, "1200000")

        val error = assertThrows<BusinessException> { create(stop, "1300000") }

        assertThat(error.result).isEqualTo(StopResult.STOP_PRICE_ALREADY_EXISTS)
        assertOnlyFirstCreateRemains(stop)
    }

    @Test
    fun `중복 확인 뒤에 다른 요청이 먼저 저장했으면 STOP_PRICE_ALREADY_EXISTS이고 저장된 값 그대로다`() {
        val stop = saveStop()
        create(stop, "1200000")
        val passingGuard = spyk(StopPriceCommandGuard(StopRepository(), StopPriceRepository()))
        justRun { passingGuard.validateNotDuplicate(any()) }
        val lateService = StopPriceService(StopPriceRepository(), passingGuard)

        val error = assertThrows<BusinessException> { db.tx { lateService.createPrice(stop, BigDecimal("1300000"), editorId) } }

        assertThat(error.result).isEqualTo(StopResult.STOP_PRICE_ALREADY_EXISTS)
        assertOnlyFirstCreateRemains(stop)
    }

    @Test
    fun `없는 단가를 수정하거나 삭제하면 STOP_PRICE_NOT_FOUND이고 이력이 없다`() {
        val stop = saveStop()

        val errors = listOf(
            assertThrows<BusinessException> { update(stop, "1300000") },
            assertThrows<BusinessException> { delete(stop) },
        )

        assertThat(errors.map { it.result }).containsExactly(StopResult.STOP_PRICE_NOT_FOUND, StopResult.STOP_PRICE_NOT_FOUND)
        assertThat(prices()).isEmpty()
        assertThat(histories()).isEmpty()
    }

    @Test
    fun `14자리 단가를 등록하면 VALIDATION_FAIL이고 저장하지 않는다`() {
        val stop = saveStop()

        val error = assertThrows<BusinessException> { create(stop, FOURTEEN_DIGITS) }

        assertThat(error.result).isEqualTo(CommonResult.VALIDATION_FAIL)
        assertThat(prices()).isEmpty()
        assertThat(histories()).isEmpty()
    }

    @Test
    fun `14자리 단가로 수정하면 VALIDATION_FAIL이고 아무것도 바뀌지 않는다`() {
        val stop = saveStop()
        create(stop, "1200000")

        val error = assertThrows<BusinessException> { update(stop, FOURTEEN_DIGITS) }

        assertThat(error.result).isEqualTo(CommonResult.VALIDATION_FAIL)
        assertOnlyFirstCreateRemains(stop)
    }

    @Test
    fun `13자리와 소수 자리가 0인 단가는 등록과 수정이 된다`() {
        val first = saveStop(1)
        val second = saveStop(2)

        create(first, THIRTEEN_DIGITS)
        create(second, "1200000.00")
        val created = prices()
        update(first, "1300000.00")
        update(second, THIRTEEN_DIGITS)

        assertThat(created).containsExactlyInAnyOrderEntriesOf(mapOf(first to THIRTEEN_DIGITS, second to "1200000"))
        assertThat(prices()).containsExactlyInAnyOrderEntriesOf(mapOf(first to "1300000", second to THIRTEEN_DIGITS))
    }

    private data class History(
        val stopPk: UUID,
        val type: StopPriceChangeType,
        val previous: String?,
        val new: String?,
        val changedBy: UUID?,
    )

    private fun assertOnlyFirstCreateRemains(stop: UUID) {
        assertThat(prices()).containsExactlyEntriesOf(mapOf(stop to "1200000"))
        assertThat(histories()).containsExactly(History(stop, StopPriceChangeType.CREATE, null, "1200000", creatorId))
    }

    private fun saveStop(number: Int = 1): UUID = db.saveStop(standardId(number), arsNo(number))

    private fun create(stop: UUID, price: String) = db.tx { service.createPrice(stop, BigDecimal(price), creatorId) }

    private fun update(stop: UUID, price: String) = db.tx { service.updatePrice(stop, BigDecimal(price), editorId) }

    private fun delete(stop: UUID) = db.tx { service.deletePrice(stop, editorId) }

    private fun prices(): Map<UUID, String> = db.tx {
        StopPriceTable.selectAll().associate { it[StopPriceTable.stopId] to plain(it[StopPriceTable.unitPrice]) }
    }

    private fun histories(): List<History> = db.tx {
        StopPriceHistoryTable.selectAll().map {
            History(
                it[StopPriceHistoryTable.stopId],
                it[StopPriceHistoryTable.changeType],
                it[StopPriceHistoryTable.previousPrice]?.let(::plain),
                it[StopPriceHistoryTable.newPrice]?.let(::plain),
                it[StopPriceHistoryTable.changedById],
            )
        }
    }

    private fun plain(price: BigDecimal): String = price.stripTrailingZeros().toPlainString()

    private companion object {

        const val THIRTEEN_DIGITS = "9999999999999"
        const val FOURTEEN_DIGITS = "10000000000000"
    }
}
