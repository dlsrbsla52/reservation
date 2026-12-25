package com.media.bus.iam.sales.zone.service

import com.media.bus.iam.port.RegionLookupPort
import com.media.bus.iam.port.dto.stop.RegionInfo
import com.media.bus.iam.sales.SalesTestDatabase
import com.media.bus.iam.sales.zone.ZONE_TEST_REGIONS
import com.media.bus.iam.sales.zone.entity.SalesZoneDistrictTable
import com.media.bus.iam.sales.zone.entity.SalesZoneTable
import com.media.bus.iam.sales.zone.entity.enums.ZoneType
import com.media.bus.iam.sales.zone.insertDistrict
import com.media.bus.iam.sales.zone.insertZone
import com.media.bus.iam.sales.zone.rejectionOf
import com.media.bus.iam.sales.zone.salesZoneService
import io.mockk.every
import io.mockk.mockk
import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.exposed.v1.jdbc.SchemaUtils
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.ValueSource
import java.time.LocalDate
import java.util.*

/** 구역 지역 겹침을 코드 숫자 모양이 아니라 stop 포트가 준 지역의 부모 정보로 판단하는지 실제 DB(H2)로 확인한다. 97740과 97745는 끝자리 규칙으로는 포함처럼 보이지만 둘 다 시도 97의 시군구다 */
@DisplayName("판매 구역 겹침과 지역 부모 정보")
class SalesZoneRegionParentSpecTest {

    private val database = SalesTestDatabase().also { it.tx { SchemaUtils.create(SalesZoneTable, SalesZoneDistrictTable) } }
    private val service = salesZoneService(regionPort(ZONE_TEST_REGIONS + PARENT_TEST_REGIONS))
    private val adminId = UUID.randomUUID()
    private val start = LocalDate.of(2090, 3, 15)

    @ParameterizedTest(name = "{0}이 먼저 있을 때 다른 구역에 {1}")
    @CsvSource("97740,97745", "97745,97740")
    fun `끝자리 규칙으로만 포함처럼 보이는 같은 시도의 두 시군구는 다른 구역에 넣을 수 있다`(existing: String, requested: String) {
        val (first, second) = twoZones()
        add(first, existing)

        assertThat(codeOf { service.addDistricts(second, listOf(requested), start, adminId) }).isNull()
        assertThat(storedCodes()).containsExactlyInAnyOrder(existing, requested)
    }

    @Test
    fun `끝자리 규칙으로만 포함처럼 보이는 두 시군구는 한 요청으로 함께 넣을 수 있다`() {
        val zoneId = database.tx { insertZone(ZoneType.STAFF) }

        assertThat(codeOf { service.addDistricts(zoneId, listOf("97740", "97745"), start, adminId) }).isNull()
        assertThat(storedCodes()).containsExactlyInAnyOrder("97740", "97745")
    }

    @Test
    fun `끝자리 규칙으로만 포함처럼 보이는 지역과 기간이 겹치도록 마지막 적용일을 늦출 수 있다`() {
        val (first, second) = twoZones()
        val end = start.plusDays(10)
        val districtId = database.tx { insertDistrict(first, "97740", start, end) }
        database.tx { insertDistrict(second, "97745", end.plusDays(5)) }

        assertThat(codeOf { service.endDistrict(first, districtId, end.plusDays(20), adminId) }).isNull()
        assertThat(storedRows()).containsExactlyInAnyOrder(Triple("97740", start, end.plusDays(20)), Triple("97745", end.plusDays(5), null))
    }

    @ParameterizedTest(name = "{0}이 먼저 있을 때 다른 구역에 {1}")
    @CsvSource(
        "97,97740",
        "97740,97",
        "97,97745",
        "97745,97",
        "41110,41111",
        "41111,41110",
        "41,41111",
        "41111,41",
        "41110,41197",
        "41197,41110",
        "41,41197",
    )
    fun `시도와 그 안의 시군구, 시와 부모 정보로 그 안에 있는 구는 다른 구역에 넣으면 A0058이다`(existing: String, requested: String) {
        val (first, second) = twoZones()
        add(first, existing)

        assertThat(codeOf { service.addDistricts(second, listOf(requested), start, adminId) }).isEqualTo("A0058")
        assertThat(storedCodes()).containsExactly(existing)
    }

    @ParameterizedTest(name = "[{0}]")
    @ValueSource(strings = ["97 97745", "97740 97", "41110 41111", "41197 41110", "41 41197"])
    fun `상위와 하위 지역을 한 요청에 함께 넣으면 A0058이고 하나도 넣지 않는다`(regionCodes: String) {
        val zoneId = database.tx { insertZone(ZoneType.STAFF) }

        assertThat(codeOf { service.addDistricts(zoneId, regionCodes.split(" "), start, adminId) }).isEqualTo("A0058")
        assertThat(storedCodes()).isEmpty()
    }

    @Test
    fun `시도와 기간이 겹치도록 그 안의 시군구 배정의 마지막 적용일을 늦추면 A0058이다`() {
        val (first, second) = twoZones()
        val end = start.plusDays(10)
        val districtId = database.tx { insertDistrict(first, "97740", start, end) }
        database.tx { insertDistrict(second, "97", end.plusDays(5)) }

        assertThat(codeOf { service.endDistrict(first, districtId, end.plusDays(20), adminId) }).isEqualTo("A0058")
        assertThat(storedRows()).containsExactlyInAnyOrder(Triple("97740", start, end), Triple("97", end.plusDays(5), null))
    }

    private fun codeOf(block: () -> Unit): String? = rejectionOf { database.tx(block) }?.result?.code

    private fun twoZones(): Pair<UUID, UUID> = database.tx { insertZone(ZoneType.STAFF) to insertZone(ZoneType.COMMON) }

    private fun add(zoneId: UUID, vararg regionCodes: String) {
        database.tx { service.addDistricts(zoneId, regionCodes.toList(), start, adminId) }
    }

    private fun storedCodes(): List<String> = storedRows().map { it.first }

    private fun storedRows(): List<Triple<String, LocalDate, LocalDate?>> = database.tx {
        SalesZoneDistrictTable.selectAll().map {
            Triple(
                it[SalesZoneDistrictTable.regionCode],
                it[SalesZoneDistrictTable.effectiveFrom],
                it[SalesZoneDistrictTable.effectiveTo],
            )
        }
    }

    private companion object {

        val PARENT_TEST_REGIONS: List<RegionInfo> = listOf(
            RegionInfo("97", "새온도", RegionInfo.SIDO, null, true),
            RegionInfo("97740", "가온군", RegionInfo.SIGUNGU, "97", true),
            RegionInfo("97745", "나래군", RegionInfo.SIGUNGU, "97", true),
            RegionInfo("41197", "한결구", "GU", "41110", true),
        )

        /** 코드로 찾기와 단계·상위 코드로 찾기 모두 regions에서 답하는 stop 포트 */
        fun regionPort(regions: List<RegionInfo>): RegionLookupPort = mockk {
            every { getRegionsByCodes(any()) } answers {
                firstArg<Collection<String>>().toSet().let { codes -> regions.filter { it.code in codes } }
            }
            every { getRegions(any(), any()) } answers {
                val level = firstArg<String?>()
                val parentCode = secondArg<String?>()
                regions.filter { it.active && (level == null || it.level == level) && (parentCode == null || it.parentCode == parentCode) }
            }
        }
    }
}
