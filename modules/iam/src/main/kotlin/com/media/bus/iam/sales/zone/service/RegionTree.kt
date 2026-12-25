package com.media.bus.iam.sales.zone.service

import com.media.bus.iam.port.dto.stop.RegionInfo

/** 한 번 읽은 지역 묶음. 사용 여부와 이름을 알려 주고, 부모 사슬로 두 지역의 겹침을 판단한다 */
internal class RegionTree(
    regions: Collection<RegionInfo>,
) {

    private val regionsByCode = regions.associateBy { it.code }

    /** 있고 사용 중인 지역이면 참이다 */
    fun isActive(code: String): Boolean = regionsByCode[code]?.active == true

    /** 지역 이름. 없는 지역이면 코드를 그대로 돌려준다 */
    fun name(code: String): String = regionsByCode[code]?.name ?: code

    /** 안내 문구에 쓰는 "이름(코드)". 없는 지역이면 코드만 돌려준다 */
    fun label(code: String): String = regionsByCode[code]?.let { "${it.name}($code)" } ?: code

    /** 두 지역이 같거나 한쪽이 부모 사슬로 다른 쪽을 품으면 참이다 */
    fun overlaps(first: String, second: String): Boolean = first in lineageOf(second) || second in lineageOf(first)

    private fun lineageOf(code: String): Set<String> {
        val lineage = linkedSetOf(code)
        var parent = regionsByCode[code]?.parentCode
        while (parent != null && lineage.add(parent)) parent = regionsByCode[parent]?.parentCode

        return lineage
    }

    companion object {

        /** codes와 그 모든 상위 지역을 부모 단계마다 한 번씩 read로 읽는다. 이미 읽은 코드는 다시 읽지 않는다 */
        fun load(codes: Collection<String>, read: (Set<String>) -> List<RegionInfo>): RegionTree {
            val regions = mutableListOf<RegionInfo>()
            val requested = mutableSetOf<String>()
            var pending = codes.toSet()

            while (pending.isNotEmpty()) {
                requested += pending
                val found = read(pending)
                regions += found
                pending = found.mapNotNull { it.parentCode }.toSet() - requested
            }

            return RegionTree(regions)
        }
    }
}
