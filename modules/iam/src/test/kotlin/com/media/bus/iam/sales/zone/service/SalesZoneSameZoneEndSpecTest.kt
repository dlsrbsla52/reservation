package com.media.bus.iam.sales.zone.service

import com.media.bus.iam.sales.SalesTestDatabase
import com.media.bus.iam.sales.zone.entity.SalesZoneDistrictTable
import com.media.bus.iam.sales.zone.entity.SalesZoneTable
import com.media.bus.iam.sales.zone.entity.enums.ZoneType
import com.media.bus.iam.sales.zone.insertDistrict
import com.media.bus.iam.sales.zone.insertZone
import com.media.bus.iam.sales.zone.rejectionOf
import com.media.bus.iam.sales.zone.salesZoneService
import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.exposed.v1.jdbc.SchemaUtils
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import java.time.LocalDate
import java.util.*

/** 마지막 적용일을 뒤로 옮길 때 같은 구역의 다음 배정과 겹치는지, 구역이 하나뿐이거나 없을 때도 규칙이 지켜지는지 확인한다 */
@DisplayName("판매 구역 같은 구역 안의 겹침")
class SalesZoneSameZoneEndSpecTest {

    private val database = SalesTestDatabase().also { it.tx { SchemaUtils.create(SalesZoneTable, SalesZoneDistrictTable) } }
    private val service = salesZoneService()
    private val adminId = UUID.randomUUID()
    private val start = LocalDate.of(2090, 3, 15)
    private val end = start.plusDays(10)

    @ParameterizedTest(name = "{0}의 마지막 적용일을 뒤로 옮길 때 같은 구역의 다음 {1}")
    @CsvSource("41110,41110", "41110,41", "41,41110", "41110,41111", "41111,41110")
    fun `마지막 적용일을 뒤로 옮겨 같은 구역의 다음 배정과 겹치면 A0058이고 바뀌지 않는다`(first: String, next: String) {
        val zoneId = database.tx { insertZone(ZoneType.STAFF) }
        val districtId = database.tx { insertDistrict(zoneId, first, start, end) }
        database.tx { insertDistrict(zoneId, next, end.plusDays(5)) }

        assertThat(codeOf { service.endDistrict(zoneId, districtId, end.plusDays(5), adminId) }).isEqualTo("A0058")
        assertThat(storedEnds()).containsExactlyInAnyOrder(first to end, next to null)
        assertThat(codeOf { service.endDistrict(zoneId, districtId, end.plusDays(4), adminId) }).isNull()
        assertThat(storedEnds()).containsExactlyInAnyOrder(first to end.plusDays(4), next to null)
    }

    @Test
    fun `구역이 하나뿐이어도 같은 지역을 겹치는 기간으로 다시 넣으면 A0058이다`() {
        val zoneId = database.tx { insertZone(ZoneType.STAFF) }
        database.tx { service.addDistricts(zoneId, listOf("41110"), start, adminId) }

        assertThat(codeOf { service.addDistricts(zoneId, listOf("41111"), start.plusDays(1), adminId) }).isEqualTo("A0058")
        assertThat(codeOf { service.addDistricts(zoneId, listOf("41111"), start, adminId) }).isEqualTo("A0058")
        assertThat(storedEnds()).containsExactly("41110" to null)
    }

    @Test
    fun `구역이 하나도 없으면 지역을 넣거나 빼도 A0056이고 아무것도 저장하지 않는다`() {
        assertThat(codeOf { service.addDistricts(UUID.randomUUID(), listOf("41110"), start, adminId) }).isEqualTo("A0056")
        assertThat(codeOf { service.endDistrict(UUID.randomUUID(), UUID.randomUUID(), start, adminId) }).isEqualTo("A0056")
        assertThat(storedEnds()).isEmpty()
    }

    private fun codeOf(block: () -> Unit): String? = rejectionOf { database.tx(block) }?.result?.code

    private fun storedEnds(): List<Pair<String, LocalDate?>> = database.tx {
        SalesZoneDistrictTable.selectAll().map { it[SalesZoneDistrictTable.regionCode] to it[SalesZoneDistrictTable.effectiveTo] }
    }
}
