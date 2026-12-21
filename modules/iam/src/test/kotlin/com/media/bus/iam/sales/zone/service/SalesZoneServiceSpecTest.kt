package com.media.bus.iam.sales.zone.service

import com.media.bus.iam.sales.SalesTestDatabase
import com.media.bus.iam.sales.entity.SalesAgencyEntity
import com.media.bus.iam.sales.zone.dto.SalesZone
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
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.ValueSource
import java.time.LocalDate
import java.util.*

/** 구역과 지역 배정의 저장 규칙을 실제 DB(H2)로 확인한다. 배정 시작일은 오늘보다 늘 뒤인 날짜를 쓴다 */
@DisplayName("판매 구역 저장 규칙")
class SalesZoneServiceSpecTest {

    private val database = SalesTestDatabase().also { it.tx { SchemaUtils.create(SalesZoneTable, SalesZoneDistrictTable) } }
    private val service = salesZoneService()
    private val adminId = UUID.randomUUID()
    private val start = LocalDate.of(2090, 3, 15)

    @Nested
    @DisplayName("구역 만들기와 이름 바꾸기")
    inner class Zone {

        @Test
        fun `파트너 구역을 만들면 회사 ID와 이름이 함께 나오고 지역은 비어 있다`() {
            val agencyId = database.saveAgency(adminId)
            val agencyName = database.tx { SalesAgencyEntity[agencyId].name }

            val created = database.tx { service.create("테스트 구역", ZoneType.PARTNER, agencyId, adminId) }

            assertThat(created).isEqualTo(SalesZone(created.id, "테스트 구역", ZoneType.PARTNER, agencyId, agencyName, emptyList()))
            assertThat(zones()).containsExactly(created)
        }

        @Test
        fun `직원 구역과 공통 구역은 회사 없이 만든다`() {
            val staff = database.tx { service.create("직원", ZoneType.STAFF, null, adminId) }
            val common = database.tx { service.create("공통", ZoneType.COMMON, null, adminId) }

            assertThat(staff).isEqualTo(SalesZone(staff.id, "직원", ZoneType.STAFF, null, null, emptyList()))
            assertThat(common).isEqualTo(SalesZone(common.id, "공통", ZoneType.COMMON, null, null, emptyList()))
            assertThat(zones()).containsExactlyInAnyOrder(staff, common)
        }

        @ParameterizedTest
        @CsvSource("PARTNER,false", "STAFF,true", "COMMON,true")
        fun `파트너 구역에 회사가 없거나 다른 종류에 회사가 있으면 A0059이고 저장하지 않는다`(zoneType: ZoneType, hasAgency: Boolean) {
            val agencyId = database.saveAgency(adminId).takeIf { hasAgency }

            assertThat(codeOf { service.create("테스트 구역", zoneType, agencyId, adminId) }).isEqualTo("A0059")
            assertThat(zones()).isEmpty()
        }

        @Test
        fun `없는 회사로 파트너 구역을 만들면 A0035이고 저장하지 않는다`() {
            assertThat(codeOf { service.create("테스트 구역", ZoneType.PARTNER, UUID.randomUUID(), adminId) }).isEqualTo("A0035")
            assertThat(zones()).isEmpty()
        }

        @Test
        fun `이미 있는 이름으로 만들거나 바꾸면 종류가 달라도 A0061이고 바뀌지 않는다`() {
            val first = database.tx { service.create("첫 구역", ZoneType.STAFF, null, adminId) }
            val second = database.tx { service.create("둘째 구역", ZoneType.COMMON, null, adminId) }

            assertThat(codeOf { service.create("첫 구역", ZoneType.COMMON, null, adminId) }).isEqualTo("A0061")
            assertThat(codeOf { service.rename(second.id, "첫 구역", adminId) }).isEqualTo("A0061")
            assertThat(zones()).containsExactlyInAnyOrder(first, second)
        }

        @Test
        fun `이름을 바꾸면 전후 값을 돌려주고 종류와 회사와 지역은 그대로다`() {
            val agencyId = database.saveAgency(adminId)
            val zone = database.tx { service.create("바꾸기 전", ZoneType.PARTNER, agencyId, adminId) }
            val withDistrict = add(zone.id, "41110")

            val change = database.tx { service.rename(zone.id, "바꾼 뒤", adminId) }

            assertThat(change.before).isEqualTo(withDistrict)
            assertThat(change.after).isEqualTo(withDistrict.copy(name = "바꾼 뒤"))
            assertThat(zones()).containsExactly(change.after)
        }

        @Test
        fun `지금 이름 그대로 바꾸는 것은 이름 겹침이 아니다`() {
            val zone = database.tx { service.create("테스트 구역", ZoneType.STAFF, null, adminId) }

            assertThat(codeOf { service.rename(zone.id, "테스트 구역", adminId) }).isNull()
            assertThat(zones()).containsExactly(zone)
        }

        @Test
        fun `없는 구역의 이름을 바꾸거나 지역을 넣고 빼면 모두 A0056이다`() {
            val districtId = database.tx { insertDistrict(insertZone(ZoneType.STAFF), "41110", start) }
            val unknownZoneId = UUID.randomUUID()

            assertThat(codeOf { service.rename(unknownZoneId, "새 이름", adminId) }).isEqualTo("A0056")
            assertThat(codeOf { service.addDistricts(unknownZoneId, listOf("11110"), start, adminId) }).isEqualTo("A0056")
            assertThat(codeOf { service.endDistrict(unknownZoneId, districtId, start, adminId) }).isEqualTo("A0056")
            assertThat(storedRows()).containsExactly(Triple("41110", start, null))
        }
    }

    @Nested
    @DisplayName("지역 넣기")
    inner class AddDistricts {

        @Test
        fun `지역을 넣으면 전후 값을 돌려주고 새 배정에 지역 이름과 시작일이 있고 종료일은 비어 있다`() {
            val zone = database.tx { service.create("테스트 구역", ZoneType.STAFF, null, adminId) }

            val change = database.tx { service.addDistricts(zone.id, listOf("11", "41110", "41130"), start, adminId) }

            assertThat(change.before).isEqualTo(zone)
            assertThat(change.after.id to change.after.name).isEqualTo(zone.id to zone.name)
            assertThat(change.after.districts.map { listOf(it.regionCode, it.regionName, it.effectiveFrom, it.effectiveTo) })
                .containsExactlyInAnyOrder(
                    listOf("11", "가람도", start, null),
                    listOf("41110", "마루시", start, null),
                    listOf("41130", "아름시", start, null),
                )
            assertThat(change.after.districts.map { it.id }.toSet()).hasSize(3)
            assertThat(zones().single().districts).containsExactlyInAnyOrderElementsOf(change.after.districts)
        }

        @ParameterizedTest(name = "{0}이 먼저 있을 때 다른 구역에 {1}")
        @CsvSource("41110,41110", "41,41110", "41110,41", "41110,41111", "41111,41110", "41,41111", "41111,41")
        fun `같은 지역이나 상위와 하위 지역을 겹치는 기간으로 다른 구역에 넣으면 넣은 순서와 상관없이 A0058이다`(existing: String, requested: String) {
            val (first, second) = twoZones()
            add(first, existing)

            assertThat(codeOf { service.addDistricts(second, listOf(requested), start, adminId) }).isEqualTo("A0058")
            assertThat(storedRows()).containsExactly(Triple(existing, start, null))
        }

        @ParameterizedTest(name = "{0}이 먼저 있을 때 다른 구역에 {1}")
        @CsvSource("41111,41113", "41110,41130", "41111,41130", "11110,11140", "41,11", "41,11110", "11110,41")
        fun `서로 포함하지 않는 지역은 기간이 같아도 다른 구역에 넣을 수 있다`(existing: String, requested: String) {
            val (first, second) = twoZones()
            add(first, existing)

            assertThat(codeOf { service.addDistricts(second, listOf(requested), start, adminId) }).isNull()
            assertThat(storedRows()).containsExactlyInAnyOrder(Triple(existing, start, null), Triple(requested, start, null))
        }

        @ParameterizedTest
        @CsvSource("PARTNER,PARTNER", "PARTNER,STAFF", "PARTNER,COMMON", "STAFF,PARTNER", "STAFF,STAFF", "COMMON,PARTNER", "COMMON,STAFF")
        fun `구역의 종류와 상관없이 다른 구역이면 겹침이다`(existing: ZoneType, requested: ZoneType) {
            val first = createZone(existing)
            val second = createZone(requested)
            add(first, "41110")

            assertThat(codeOf { service.addDistricts(second, listOf("41110"), start, adminId) }).isEqualTo("A0058")
        }

        @Test
        fun `같은 회사의 두 구역에도 같은 지역을 넣을 수 없다`() {
            val agencyId = database.saveAgency(adminId)
            val (first, second) = database.tx { List(2) { insertZone(ZoneType.PARTNER, agencyId) } }
            add(first, "41110")

            assertThat(codeOf { service.addDistricts(second, listOf("41110"), start, adminId) }).isEqualTo("A0058")
        }

        @ParameterizedTest(name = "{0}이 끝난 뒤 다른 구역에 {1}")
        @CsvSource("41110,41110", "41,41110", "41110,41", "41110,41111", "41111,41110")
        fun `이전 배정의 종료일 당일부터 넣으면 겹침이고 다음 날부터 넣으면 겹침이 아니다`(existing: String, requested: String) {
            val (first, second) = twoZones()
            val end = start.plusDays(10)
            database.tx { insertDistrict(first, existing, start, end) }

            assertThat(codeOf { service.addDistricts(second, listOf(requested), end.minusDays(1), adminId) }).isEqualTo("A0058")
            assertThat(codeOf { service.addDistricts(second, listOf(requested), end, adminId) }).isEqualTo("A0058")
            assertThat(codeOf { service.addDistricts(second, listOf(requested), end.plusDays(1), adminId) }).isNull()
            assertThat(storedRows())
                .containsExactlyInAnyOrder(Triple(existing, start, end), Triple(requested, end.plusDays(1), null))
        }

        @Test
        fun `나중에 시작하는 배정이 다른 구역에 있으면 그보다 먼저 시작하는 배정도 겹침이다`() {
            val (first, second) = twoZones()
            database.tx { insertDistrict(first, "41110", start.plusDays(100), start.plusDays(200)) }

            assertThat(codeOf { service.addDistricts(second, listOf("41110"), start, adminId) }).isEqualTo("A0058")
            assertThat(codeOf { service.addDistricts(second, listOf("41110"), start.plusDays(150), adminId) }).isEqualTo("A0058")
            assertThat(codeOf { service.addDistricts(second, listOf("41110"), start.plusDays(201), adminId) }).isNull()
        }

        @Test
        fun `A0058 메시지에는 겹치는 지역과 그 지역이 들어 있는 구역만 나온다`() {
            val (overlapped, unrelated, target) = database.tx {
                listOf("겹치는구역", "상관없는구역", "넣을구역").map { insertZone(ZoneType.STAFF, name = it) }
            }
            add(overlapped, "41110")
            add(unrelated, "41130")

            val rejection = rejectionOf { database.tx { service.addDistricts(target, listOf("11110", "41110"), start, adminId) } }

            assertThat(rejection?.result?.code).isEqualTo("A0058")
            assertThat(rejection?.message).contains("겹치는구역").containsAnyOf("마루시", "41110")
            assertThat(rejection?.message).doesNotContain("상관없는구역", "너울구", "11110", "아름시", "41130")
        }

        @ParameterizedTest(name = "[{0}]")
        @ValueSource(strings = ["41 41110", "41110 41", "41110 41111", "41111 41110", "41 41111", "11110 41 41110"])
        fun `한 요청 안에 상위와 하위 지역이 함께 있으면 A0058이고 하나도 넣지 않는다`(regionCodes: String) {
            val zoneId = createZone(ZoneType.STAFF)

            assertThat(codeOf { service.addDistricts(zoneId, regionCodes.split(" "), start, adminId) }).isEqualTo("A0058")
            assertThat(storedRows()).isEmpty()
        }

        @ParameterizedTest(name = "[{0}]")
        @ValueSource(strings = ["41110 41110", "41 41", "11110 41110 41110"])
        fun `한 요청에 같은 지역이 두 번 있으면 A0058이고 하나도 넣지 않는다`(regionCodes: String) {
            val zoneId = createZone(ZoneType.STAFF)

            assertThat(codeOf { service.addDistricts(zoneId, regionCodes.split(" "), start, adminId) }).isEqualTo("A0058")
            assertThat(storedRows()).isEmpty()
        }

        @ParameterizedTest(name = "{0}이 있는 구역에 다시 {1}")
        @CsvSource("41110,41110", "41,41110", "41110,41", "41110,41111", "41111,41110", "41,41111", "41111,41")
        fun `같은 구역에도 이미 있는 지역이나 그 상위와 하위를 겹치는 기간으로 다시 넣으면 A0058이고 하나도 넣지 않는다`(existing: String, requested: String) {
            val zoneId = createZone(ZoneType.PARTNER)
            add(zoneId, existing)

            assertThat(codeOf { service.addDistricts(zoneId, listOf("11110", requested), start.plusDays(1), adminId) }).isEqualTo("A0058")
            assertThat(storedRows()).containsExactly(Triple(existing, start, null))
        }

        @ParameterizedTest(name = "{0}이 끝난 뒤 같은 구역에 {1}")
        @CsvSource("41110,41110", "41,41110", "41110,41", "41110,41111", "41111,41110")
        fun `같은 구역에서도 종료일 당일부터 넣으면 겹침이고 다음 날부터 넣으면 받는다`(existing: String, requested: String) {
            val zoneId = createZone(ZoneType.PARTNER)
            val end = start.plusDays(10)
            database.tx { insertDistrict(zoneId, existing, start, end) }

            assertThat(codeOf { service.addDistricts(zoneId, listOf(requested), end, adminId) }).isEqualTo("A0058")
            assertThat(codeOf { service.addDistricts(zoneId, listOf(requested), end.plusDays(1), adminId) }).isNull()
            assertThat(storedRows())
                .containsExactlyInAnyOrder(Triple(existing, start, end), Triple(requested, end.plusDays(1), null))
        }

        @Test
        fun `여러 지역 가운데 하나라도 다른 구역과 겹치면 나머지도 넣지 않는다`() {
            val (first, second) = twoZones()
            add(first, "41130")

            assertThat(codeOf { service.addDistricts(second, listOf("11110", "41130", "11140"), start, adminId) }).isEqualTo("A0058")
            assertThat(storedRows()).containsExactly(Triple("41130", start, null))
        }

        @ParameterizedTest(name = "[{0}]")
        @ValueSource(strings = ["11990", "41999", "99", "41110 11990", "41999 41110"])
        fun `사용 중이 아니거나 없는 지역 코드가 하나라도 있으면 A0060이고 하나도 넣지 않는다`(regionCodes: String) {
            val zoneId = createZone(ZoneType.STAFF)

            assertThat(codeOf { service.addDistricts(zoneId, regionCodes.split(" "), start, adminId) }).isEqualTo("A0060")
            assertThat(storedRows()).isEmpty()
        }
    }

    @Nested
    @DisplayName("지역 빼기")
    inner class EndDistrict {

        @ParameterizedTest(name = "시작일에서 {0}일 뒤를 마지막 적용일로 정한다")
        @ValueSource(longs = [0, 1, 30])
        fun `마지막 적용일이 시작일과 같거나 뒤면 그날까지 적용되고 다음 날부터 빠진다`(days: Long) {
            val zoneId = createZone(ZoneType.STAFF)
            val before = add(zoneId, "41110")
            val end = start.plusDays(days)

            val change = database.tx { service.endDistrict(zoneId, before.districts.single().id, end, adminId) }

            assertThat(change.before).isEqualTo(before)
            assertThat(change.after).isEqualTo(before.copy(districts = listOf(before.districts.single().copy(effectiveTo = end))))
            assertThat(zones(end).single()).isEqualTo(change.after)
            assertThat(zones(end.plusDays(1)).single().districts).isEmpty()
        }

        @ParameterizedTest(name = "시작일에서 {0}일 앞을 마지막 적용일로 정한다")
        @ValueSource(longs = [1, 30])
        fun `마지막 적용일이 시작일보다 앞이면 그 배정만 지운다`(days: Long) {
            val zoneId = createZone(ZoneType.STAFF)
            val before = add(zoneId, "41110", "11110")
            val (removed, kept) = before.districts.partition { it.regionCode == "41110" }

            val change = database.tx { service.endDistrict(zoneId, removed.single().id, start.minusDays(days), adminId) }

            assertThat(change.before?.districts).containsExactlyInAnyOrderElementsOf(before.districts)
            assertThat(change.after.districts).isEqualTo(kept)
            assertThat(storedRows()).containsExactly(Triple("11110", start, null))
        }

        @Test
        fun `뺀 지역은 마지막 적용일 다음 날부터 다른 구역에 넣을 수 있다`() {
            val (first, second) = twoZones()
            val districtId = add(first, "41110").districts.single().id
            database.tx { service.endDistrict(first, districtId, start.plusDays(5), adminId) }

            assertThat(codeOf { service.addDistricts(second, listOf("41110"), start.plusDays(5), adminId) }).isEqualTo("A0058")
            assertThat(codeOf { service.addDistricts(second, listOf("41110"), start.plusDays(6), adminId) }).isNull()
        }

        @Test
        fun `지운 배정의 지역은 같은 기간으로 다른 구역에 넣을 수 있다`() {
            val (first, second) = twoZones()
            val districtId = add(first, "41110").districts.single().id
            database.tx { service.endDistrict(first, districtId, start.minusDays(1), adminId) }

            assertThat(codeOf { service.addDistricts(second, listOf("41110"), start, adminId) }).isNull()
        }

        @Test
        fun `마지막 적용일을 뒤로 옮겨 다른 구역의 배정과 겹치면 A0058이고 바뀌지 않는다`() {
            val (first, second) = twoZones()
            val end = start.plusDays(10)
            val districtId = database.tx { insertDistrict(first, "41110", start, end) }
            database.tx { insertDistrict(second, "41", end.plusDays(5)) }

            assertThat(codeOf { service.endDistrict(first, districtId, end.plusDays(5), adminId) }).isEqualTo("A0058")
            assertThat(storedRows()).containsExactlyInAnyOrder(Triple("41110", start, end), Triple("41", end.plusDays(5), null))
            assertThat(codeOf { service.endDistrict(first, districtId, end.plusDays(4), adminId) }).isNull()
        }

        @Test
        fun `그 구역에 없는 배정이면 A0062이고 다른 구역의 배정은 그대로다`() {
            val (first, second) = twoZones()
            val districtOfFirst = add(first, "41110").districts.single().id

            assertThat(codeOf { service.endDistrict(first, UUID.randomUUID(), start, adminId) }).isEqualTo("A0062")
            assertThat(codeOf { service.endDistrict(second, districtOfFirst, start, adminId) }).isEqualTo("A0062")
            assertThat(codeOf { service.endDistrict(second, districtOfFirst, start.minusDays(1), adminId) }).isEqualTo("A0062")
            assertThat(storedRows()).containsExactly(Triple("41110", start, null))
        }
    }

    @Nested
    @DisplayName("조회")
    inner class Find {

        @Test
        fun `기준일에 적용 중이거나 그 뒤에 시작하는 지역만 나온다`() {
            val end = start.plusDays(10)
            val zoneId = database.tx {
                insertZone(ZoneType.COMMON).also {
                    insertDistrict(it, "41110", start, end)
                    insertDistrict(it, "11110", start.plusDays(20))
                }
            }

            fun codesOn(date: LocalDate) = zones(date).single { it.id == zoneId }.districts.map { it.regionCode }

            assertThat(codesOn(start.minusDays(1))).containsExactlyInAnyOrder("41110", "11110")
            assertThat(codesOn(start)).containsExactlyInAnyOrder("41110", "11110")
            assertThat(codesOn(end)).containsExactlyInAnyOrder("41110", "11110")
            assertThat(codesOn(end.plusDays(1))).containsExactly("11110")
            assertThat(codesOn(start.plusYears(5))).containsExactly("11110")
        }

        @Test
        fun `구역을 이름순으로 회사 이름과 지역 이름을 채워 돌려주고 지역이 없는 구역도 나온다`() {
            val agencyId = database.saveAgency(adminId)
            val agencyName = database.tx { SalesAgencyEntity[agencyId].name }
            database.tx {
                insertZone(ZoneType.STAFF, name = "C-구역")
                insertDistrict(insertZone(ZoneType.COMMON, name = "A-구역"), "41", start)
                insertDistrict(insertZone(ZoneType.PARTNER, agencyId, "B-구역"), "11110", start, start.plusDays(3))
            }

            val zones = zones(start)

            assertThat(zones.map { listOf(it.name, it.zoneType, it.agencyId, it.agencyName) }).containsExactly(
                listOf("A-구역", ZoneType.COMMON, null, null),
                listOf("B-구역", ZoneType.PARTNER, agencyId, agencyName),
                listOf("C-구역", ZoneType.STAFF, null, null),
            )
            assertThat(zones.map { zone -> zone.districts.map { listOf(it.regionCode, it.regionName, it.effectiveFrom, it.effectiveTo) } })
                .containsExactly(
                    listOf(listOf("41", "라온도", start, null)),
                    listOf(listOf("11110", "너울구", start, start.plusDays(3))),
                    emptyList(),
                )
        }
    }

    private fun codeOf(block: () -> Unit): String? = rejectionOf { database.tx(block) }?.result?.code

    private fun zones(date: LocalDate = start): List<SalesZone> = database.tx { service.findAll(date) }

    private fun createZone(zoneType: ZoneType): UUID {
        val agencyId = if (zoneType == ZoneType.PARTNER) database.saveAgency(adminId) else null

        return database.tx { insertZone(zoneType, agencyId) }
    }

    private fun twoZones(): Pair<UUID, UUID> = createZone(ZoneType.PARTNER) to createZone(ZoneType.PARTNER)

    private fun add(zoneId: UUID, vararg regionCodes: String): SalesZone =
        database.tx { service.addDistricts(zoneId, regionCodes.toList(), start, adminId) }.after

    private fun storedRows(): List<Triple<String, LocalDate, LocalDate?>> = database.tx {
        SalesZoneDistrictTable.selectAll().map {
            Triple(
                it[SalesZoneDistrictTable.regionCode],
                it[SalesZoneDistrictTable.effectiveFrom],
                it[SalesZoneDistrictTable.effectiveTo],
            )
        }
    }
}
