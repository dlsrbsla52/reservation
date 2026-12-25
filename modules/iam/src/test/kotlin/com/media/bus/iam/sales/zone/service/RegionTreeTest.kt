package com.media.bus.iam.sales.zone.service

import com.media.bus.iam.port.dto.stop.RegionInfo
import com.media.bus.iam.sales.zone.ZONE_TEST_REGIONS
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource

@DisplayName("지역 묶음의 겹침 판단")
class RegionTreeTest {

    private val requests = mutableListOf<Set<String>>()

    @ParameterizedTest(name = "{0}과 {1}의 겹침은 {2}")
    @CsvSource(
        "41110,41110,true",
        "41,41110,true",
        "41110,41111,true",
        "41,41111,true",
        "41111,41113,false",
        "41110,41130,false",
        "41,11110,false",
        "99,99,true",
        "99,41,false",
    )
    fun `같은 지역이거나 부모 사슬로 한쪽이 다른 쪽을 품으면 순서와 상관없이 겹친다`(
        first: String,
        second: String,
        expected: Boolean,
    ) {
        val tree = load(listOf(first, second))

        assertThat(listOf(tree.overlaps(first, second), tree.overlaps(second, first))).containsOnly(expected)
    }

    @Test
    fun `지역은 부모 단계마다 한 번씩만 읽고 이미 읽은 코드는 다시 읽지 않는다`() {
        load(listOf("41111", "41113", "41110", "11110", "41111"))

        assertThat(requests).containsExactly(setOf("41111", "41113", "41110", "11110"), setOf("41", "11"))
    }

    @Test
    fun `읽을 지역이 없으면 조회하지 않는다`() {
        load(emptyList())

        assertThat(requests).isEmpty()
    }

    @Test
    fun `부모 정보가 서로를 가리켜도 읽기와 겹침 판단이 끝난다`() {
        val cyclic = listOf(
            RegionInfo("A", "가", RegionInfo.SIGUNGU, "B", true),
            RegionInfo("B", "나", RegionInfo.SIGUNGU, "A", true),
            RegionInfo("C", "다", RegionInfo.SIGUNGU, null, true),
        )

        val tree = load(listOf("A", "C"), cyclic)

        assertThat(requests).containsExactly(setOf("A", "C"), setOf("B"))
        assertThat(tree.overlaps("A", "B")).isTrue()
        assertThat(tree.overlaps("A", "C")).isFalse()
    }

    @Test
    fun `사용하지 않거나 없는 지역은 사용 중이 아니고 없는 지역의 이름은 코드다`() {
        val tree = load(listOf("41110", "11990", "99"))

        assertThat(listOf("41110", "11990", "99").map(tree::isActive)).containsExactly(true, false, false)
        assertThat(listOf("41110", "11990", "99").map(tree::label)).containsExactly("마루시(41110)", "폐지구(11990)", "99")
        assertThat(listOf("41110", "99").map(tree::name)).containsExactly("마루시", "99")
    }

    private fun load(codes: List<String>, regions: List<RegionInfo> = ZONE_TEST_REGIONS): RegionTree = RegionTree.load(codes) { requested ->
        requests += requested
        regions.filter { it.code in requested }
    }
}
