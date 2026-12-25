package com.media.bus.iam.port

import com.media.bus.iam.port.dto.stop.RegionInfo

/** 지역(시도·시군구) 기준 데이터를 읽는 stop 모듈 포트 */
interface RegionLookupPort {

    /** 사용 중인 시도·시군구를 코드순으로 조회한다. level(SIDO | SIGUNGU)이 다르면 400, parentCode가 시도 2자리가 아니면 400. */
    fun getRegions(level: String?, parentCode: String?): List<RegionInfo>

    /** 코드들로 지역을 조회한다(사용 안 함 포함). 없거나 형식이 다른 코드는 빠진다. */
    fun getRegionsByCodes(codes: Collection<String>): List<RegionInfo>
}
