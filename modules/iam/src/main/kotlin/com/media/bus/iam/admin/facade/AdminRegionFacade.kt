package com.media.bus.iam.admin.facade

import com.media.bus.iam.admin.dto.AdminRegionResponse
import com.media.bus.iam.port.RegionLookupPort
import org.springframework.stereotype.Service

/** 관리자 지역 조회 Facade. 지역 기준 데이터는 stop 모듈이 갖고 포트로 읽는다 */
@Service
class AdminRegionFacade(
    private val regionLookupPort: RegionLookupPort,
) {

    /** 사용 중인 시도·시군구를 코드순으로 돌려준다 */
    fun findRegions(level: String?, parentCode: String?): List<AdminRegionResponse> =
        regionLookupPort.getRegions(level, parentCode).map(AdminRegionResponse::of)
}
