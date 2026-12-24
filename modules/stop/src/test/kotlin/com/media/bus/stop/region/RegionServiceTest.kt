package com.media.bus.stop.region

import com.media.bus.common.exceptions.BusinessException
import com.media.bus.stop.region.entity.RegionEntity
import com.media.bus.stop.region.entity.RegionLevel
import com.media.bus.stop.region.entity.RegionTable
import com.media.bus.stop.region.repository.RegionRepository
import com.media.bus.stop.region.service.RegionService
import com.media.bus.stop.result.StopResult
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.SchemaUtils
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import java.util.*

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class RegionServiceTest {

    private val service = RegionService(RegionRepository())
    private lateinit var database: Database

    @BeforeAll
    fun setUp() {
        database =
            Database.connect(
                "jdbc:h2:mem:region_${UUID.randomUUID().toString().take(8)};MODE=PostgreSQL;DB_CLOSE_DELAY=-1",
                driver = "org.h2.Driver",
            )
        transaction(database) {
            exec("CREATE SCHEMA IF NOT EXISTS stop")
            SchemaUtils.create(RegionTable)
            RegionSeedCsv.insertAll()
            RegionEntity.create("11990", "폐지구", RegionLevel.SIGUNGU, "11", active = false)
        }
    }

    @Test
    fun `단계와 상위 코드로 사용 중인 지역만 코드순으로 준다`() {
        val sido = tx { service.findAll(RegionLevel.SIDO, null) }
        val seoul = tx { service.findAll(RegionLevel.SIGUNGU, "11") }
        val all = tx { service.findAll(null, null) }

        assertThat(sido.map { it.code }).hasSize(16).isSorted.startsWith("11", "12").contains("36", "41", "52")
        assertThat(seoul.map { it.name }).containsExactlyInAnyOrderElementsOf(RegionSeedTest.GRADE_TABLE_SEOUL_DISTRICTS)
        assertThat(seoul.map { it.code }).isSorted.doesNotContain("11990")
        assertThat(seoul).allMatch { it.parentCode == "11" && it.level == RegionLevel.SIGUNGU && it.active }
        assertThat(all).hasSize(246)
    }

    @Test
    fun `상위 코드가 시도 2자리가 아니면 거절한다`() {
        listOf("1", "11680", "서울").forEach { parentCode ->
            assertRejected(StopResult.INVALID_REGION_CODE) { service.findAll(RegionLevel.SIGUNGU, parentCode) }
        }
    }

    @Test
    fun `코드로 하나를 찾고 없으면 404 형식이 다르면 400이다`() {
        assertThat(
            tx {
                service.find("41110")
            }.let { Triple(it.name, it.level, it.parentCode) },
        ).isEqualTo(Triple("수원시", RegionLevel.SIGUNGU, "41"))
        assertThat(tx { service.find("11990") }.active).isFalse()
        assertRejected(StopResult.REGION_NOT_FOUND) { service.find("99") }
        assertRejected(StopResult.INVALID_REGION_CODE) { service.find("SIDO-A") }
    }

    @Test
    fun `상위 사슬은 아래에서 위로 주고 이름은 상위부터 붙이며 없는 코드는 비어 있다`() {
        val chains = tx { service.findChains(listOf("41110", "41", "99999", "41110")) }
        val names = tx { service.findFullNames(listOf("41110", "41", "99999", "11990")) }

        assertThat(chains).isEqualTo(mapOf("41110" to listOf("41110", "41"), "41" to listOf("41"), "99999" to emptyList<String>()))
        assertThat(names).isEqualTo(mapOf("41110" to "경기도 수원시", "41" to "경기도", "99999" to "", "11990" to "서울특별시 폐지구"))
        assertThat(tx { service.findChains(emptyList()) }).isEmpty()
    }

    @Test
    fun `코드 묶음 조회는 사용 안 함도 주고 없거나 형식이 다른 코드는 뺀다`() {
        val found = tx { service.findByCodes(listOf("11", "11110", "11990", "99999", "GU-1", "11110")) }

        assertThat(found.map { it.code to it.active }).containsExactlyInAnyOrder("11" to true, "11110" to true, "11990" to false)
        assertThat(tx { service.findByCodes(emptyList()) }).isEmpty()
    }

    @Test
    fun `이름 변환은 시도 표기 차이를 맞추고 시군구 이름이 없으면 시도를 준다`() {
        fun code(sido: String, sigungu: String?) = tx { service.resolve(sido, sigungu) }?.code

        assertThat(code("서울특별시", "종로구")).isEqualTo("11110")
        assertThat(code("서울시", " 종로구 ")).isEqualTo("11110")
        assertThat(code("서울", "중구")).isEqualTo("11140")
        assertThat(code("부산광역시", "중구")).isEqualTo("26110")
        assertThat(code("경기도", null)).isEqualTo("41")
        assertThat(code("경기", "")).isEqualTo("41")
        assertThat(code("경기도", "수원시")).isEqualTo("41110")
        assertThat(code("강원도", null)).isEqualTo("51")
        assertThat(code("전라북도", "전주시")).isEqualTo("52110")
        assertThat(code("세종시", null)).isEqualTo("36")
    }

    @Test
    fun `이름 변환은 없는 이름과 다른 시도의 시군구와 사용 안 함 지역을 찾지 않는다`() {
        assertThat(tx { service.resolve("없는도", null) }).isNull()
        assertThat(tx { service.resolve("서울특별시", "수원시") }).isNull()
        assertThat(tx { service.resolve("서울특별시", "폐지구") }).isNull()
        assertThat(tx { service.resolve("경기도", "장안구") }).isNull()
    }

    private fun <T> tx(block: () -> T): T = transaction(database) { block() }

    private fun assertRejected(expected: StopResult, block: () -> Unit) {
        assertThatThrownBy { tx(block) }.isInstanceOf(BusinessException::class.java).extracting("result").isEqualTo(expected)
    }
}
