package com.media.bus.stop.service

import com.media.bus.stop.entity.StopPriceHistoryTable
import com.media.bus.stop.entity.StopPriceTable
import com.media.bus.stop.grade.GradeTestDatabase
import com.media.bus.stop.grade.GradeTestDatabase.Companion.arsNo
import com.media.bus.stop.grade.GradeTestDatabase.Companion.standardId
import com.media.bus.stop.guard.StopPriceCommandGuard
import com.media.bus.stop.repository.StopPriceRepository
import com.media.bus.stop.repository.StopRepository
import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.SchemaUtils
import org.jetbrains.exposed.v1.jdbc.deleteAll
import org.jetbrains.exposed.v1.jdbc.update
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import java.math.BigDecimal
import java.util.*

/** 정류장별 단가의 등록·수정·조회가 돌려주는 값을 H2로 확인한다. 저장되는 단가와 이력은 `StopPriceSpecTest`가 확인한다. 금액은 지어낸 값이다 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@DisplayName("정류장별 단가 응답")
class StopPriceServiceTest {

    private val db = GradeTestDatabase()
    private val repository = StopPriceRepository()
    private val service = StopPriceService(repository, StopPriceCommandGuard(StopRepository(), repository))
    private val creatorId = UUID.randomUUID()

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
    fun `등록하면 저장한 정류소와 단가와 등록자를 돌려준다`() {
        val stop = saveStop()

        val created = db.tx { service.createPrice(stop, BigDecimal("1200000.00"), creatorId) }

        assertThat(created.stopId).isEqualTo(stop)
        assertThat(created.unitPrice).isEqualByComparingTo("1200000")
        assertThat(created.registeredById).isEqualTo(creatorId)
        assertThat(db.tx { service.getPrice(stop) }?.id).isEqualTo(created.id)
    }

    @Test
    fun `수정하면 같은 단가 줄의 새 단가를 돌려주고 등록자는 그대로다`() {
        val stop = saveStop()
        val created = db.tx { service.createPrice(stop, BigDecimal("1000000"), creatorId) }

        val updated = db.tx { service.updatePrice(stop, BigDecimal("1500000"), UUID.randomUUID()) }

        assertThat(updated.id).isEqualTo(created.id)
        assertThat(updated.stopId).isEqualTo(stop)
        assertThat(updated.unitPrice).isEqualByComparingTo("1500000")
        assertThat(updated.registeredById).isEqualTo(creatorId)
    }

    @Test
    fun `등록된 단가가 없으면 조회 결과가 null이다`() {
        assertThat(db.tx { service.getPrice(saveStop()) }).isNull()
    }

    @Test
    fun `이미 읽은 단가도 잠금 조회는 DB의 최신 값으로 돌려준다`() {
        val stop = saveStop()
        db.tx { service.createPrice(stop, BigDecimal("1000000"), creatorId) }

        val locked = db.tx {
            repository.findByStopId(stop)
            StopPriceTable.update({ StopPriceTable.stopId eq stop }) { it[unitPrice] = BigDecimal("1500000") }
            repository.findByStopIdForUpdate(stop)?.unitPrice
        }

        assertThat(locked).isEqualByComparingTo("1500000")
    }

    private fun saveStop(): UUID = db.saveStop(standardId(1), arsNo(1))
}
