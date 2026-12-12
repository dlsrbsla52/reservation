package com.media.bus.stop.region

import com.media.bus.stop.region.entity.RegionLevel
import com.media.bus.stop.region.support.RegionCodes
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class RegionSeedTest {

    private val rows = RegionSeedCsv.rows()
    private val sido = rows.filter { it.level == RegionLevel.SIDO }
    private val sigungu = rows.filter { it.level == RegionLevel.SIGUNGU }

    @Test
    fun `시드는 사용 중인 시도 16개와 시군구 230개다`() {
        assertThat(sido).hasSize(16)
        assertThat(sigungu).hasSize(230)
        assertThat(rows).allMatch { it.active }
        assertThat(rows.map { it.code }).doesNotHaveDuplicates()
    }

    @Test
    fun `시도는 2자리이고 상위가 없으며 시군구는 5자리이고 상위 코드가 코드 앞 2자리인 시도다`() {
        val sidoCodes = sido.map { it.code }.toSet()

        assertThat(sido).allMatch { RegionCodes.isSido(it.code) && it.parentCode == null }
        assertThat(sigungu).allMatch { RegionCodes.isSigungu(it.code) && it.parentCode == it.code.take(2) && it.parentCode in sidoCodes }
        assertThat(sidoCodes).containsAll(sigungu.mapNotNull { it.parentCode }.toSet())
    }

    @Test
    fun `서울 시군구는 등급표의 서울 자치구 25개와 이름이 같다`() {
        val seoul = sigungu.filter { it.parentCode == "11" }.map { it.name }

        assertThat(sido.single { it.code == "11" }.name).isEqualTo("서울특별시")
        assertThat(seoul).containsExactlyInAnyOrderElementsOf(GRADE_TABLE_SEOUL_DISTRICTS)
    }

    @Test
    fun `일반구는 넣지 않고 같은 시도 안에서 시군구 이름이 겹치지 않는다`() {
        assertThat(sigungu).noneMatch { it.name.contains(' ') }
        assertThat(sigungu.map { it.parentCode to it.name }).doesNotHaveDuplicates()
        assertThat(sigungu.map { it.code }).contains("41110").doesNotContain("41111", "41113")
    }

    companion object {

        val GRADE_TABLE_SEOUL_DISTRICTS = listOf(
            "종로구", "중구", "용산구", "성동구", "광진구", "동대문구", "중랑구", "성북구", "강북구", "도봉구", "노원구", "은평구", "서대문구",
            "마포구", "양천구", "강서구", "구로구", "금천구", "영등포구", "동작구", "관악구", "서초구", "강남구", "송파구", "강동구",
        )
    }
}
