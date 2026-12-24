package com.media.bus.app.adapter

import com.media.bus.iam.port.RegionLookupPort
import com.media.bus.iam.port.dto.stop.RegionInfo
import com.media.bus.stop.region.dto.RegionResponse
import com.media.bus.stop.region.entity.RegionLevel
import com.media.bus.stop.region.service.RegionService
import org.springframework.stereotype.Component

/** iam 지역 조회 → stop 어댑터 */
@Component
class IamRegionLookupAdapter(
    private val regionService: RegionService,
) : RegionLookupPort {

    override fun getRegions(level: String?, parentCode: String?): List<RegionInfo> = callProvider {
        regionService.findAll(parseOptionalCode(level, RegionLevel::fromName), parentCode).map(::toRegionInfo)
    }

    override fun getRegionsByCodes(codes: Collection<String>): List<RegionInfo> {
        if (codes.isEmpty()) return emptyList()

        return callProvider { regionService.findByCodes(codes).map(::toRegionInfo) }
    }

    private fun toRegionInfo(region: RegionResponse) = RegionInfo(
        code = region.code,
        name = region.name,
        level = region.level.name,
        parentCode = region.parentCode,
        active = region.active,
    )
}
