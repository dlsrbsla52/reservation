package com.media.bus.stop.region.service

import com.media.bus.common.exceptions.BusinessException
import com.media.bus.stop.region.dto.RegionResponse
import com.media.bus.stop.region.entity.RegionEntity
import com.media.bus.stop.region.entity.RegionLevel
import com.media.bus.stop.region.repository.RegionRepository
import com.media.bus.stop.region.support.RegionCodes
import com.media.bus.stop.region.support.RegionNames
import com.media.bus.stop.result.StopResult
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

/** 시도·시군구 지역 기준 데이터 조회 서비스. 다른 모듈은 app 어댑터를 거쳐 부른다 */
@Service
class RegionService(
    private val regionRepository: RegionRepository,
) {

    /** 사용 중인 지역을 코드순으로 돌려준다. parentCode는 시도 코드(2자리)여야 한다 */
    @Transactional(readOnly = true)
    fun findAll(level: RegionLevel?, parentCode: String?): List<RegionResponse> {
        if (parentCode != null && !RegionCodes.isSido(parentCode)) {
            throw BusinessException(StopResult.INVALID_REGION_CODE)
        }

        return regionRepository.findActive(level, parentCode).map(RegionResponse::from)
    }

    /** 코드로 지역 하나를 돌려준다(사용 안 함 포함). 없으면 404 */
    @Transactional(readOnly = true)
    fun find(code: String): RegionResponse {
        if (!RegionCodes.isSido(code) && !RegionCodes.isSigungu(code)) {
            throw BusinessException(StopResult.INVALID_REGION_CODE)
        }

        return regionRepository.findByCode(code)?.let(RegionResponse::from) ?: throw BusinessException(StopResult.REGION_NOT_FOUND)
    }

    /** 코드들로 지역을 한 번에 돌려준다(사용 안 함 포함). 없거나 형식이 다른 코드는 빠진다 */
    @Transactional(readOnly = true)
    fun findByCodes(codes: Collection<String>): List<RegionResponse> =
        regionRepository.findByCodes(codes.filter { RegionCodes.isSido(it) || RegionCodes.isSigungu(it) }.toSet()).map(RegionResponse::from)

    /** 코드마다 상위로 올라간 지역 코드 목록(아래 → 위). 없는 코드는 빈 목록이다 */
    @Transactional(readOnly = true)
    fun findChains(codes: Collection<String>): Map<String, List<String>> =
        chains(codes.toSet()).mapValues { (_, chain) -> chain.map { it.code } }

    /** 코드마다 "경기도 수원시"처럼 상위부터 붙인 지역 이름. 없는 코드는 빈 글자다 */
    @Transactional(readOnly = true)
    fun findFullNames(codes: Collection<String>): Map<String, String> =
        chains(codes.toSet()).mapValues { (_, chain) -> chain.reversed().joinToString(" ") { it.name } }

    /** 시도·시군구 이름을 사용 중인 지역으로 바꾼다. 시군구 이름이 비면 시도를, 있으면 그 시도의 시군구를 돌려주고 못 찾으면 null이다 */
    @Transactional(readOnly = true)
    fun resolve(sidoName: String, sigunguName: String?): RegionResponse? {
        val sido = regionRepository.findActiveSido(RegionNames.sido(sidoName)) ?: return null
        val sigungu = sigunguName?.let(RegionNames::sigungu)?.takeIf { it.isNotEmpty() } ?: return RegionResponse.from(sido)

        return regionRepository.findActiveSigungu(sido.code, sigungu)?.let(RegionResponse::from)
    }

    private fun chains(codes: Set<String>): Map<String, List<RegionEntity>> {
        val regions = loadWithParents(codes)

        return codes.associateWith { code -> generateSequence(regions[code]) { it.parentCode?.let(regions::get) }.toList() }
    }

    /** 코드와 그 상위 지역을 한 단계씩 묶음으로 읽는다 */
    private fun loadWithParents(codes: Set<String>): Map<String, RegionEntity> {
        val loaded = mutableMapOf<String, RegionEntity>()
        var pending = codes

        while (pending.isNotEmpty()) {
            val found = regionRepository.findByCodes(pending)
            found.forEach { loaded[it.code] = it }
            pending = found.mapNotNull { it.parentCode }.filter { it !in loaded }.toSet()
        }

        return loaded
    }
}
