package com.media.bus.stop.grade.service

import com.media.bus.common.web.wrapper.PageResult
import com.media.bus.stop.grade.dto.BookableStopView
import com.media.bus.stop.grade.dto.GradeCandidate
import com.media.bus.stop.grade.dto.ManagedStopInfo
import com.media.bus.stop.grade.dto.ManagedStopView
import com.media.bus.stop.grade.entity.enums.SalesGrade
import com.media.bus.stop.grade.repository.GradeTableRepository
import com.media.bus.stop.grade.repository.ManagedStopRepository
import com.media.bus.stop.region.repository.RegionRepository
import java.util.*

/** 관리 대상 정류장 조회 서비스 */
class ManagedStopQueryService(
    private val managedStopRepository: ManagedStopRepository,
    private val gradeTableRepository: GradeTableRepository,
    private val regionRepository: RegionRepository,
) {

    fun findPage(
        keyword: String?,
        grade: SalesGrade?,
        page: Int,
        size: Int,
    ): PageResult<ManagedStopView> = TODO()

    /** 부킹할 수 있는 정류장만 이름순으로 돌려준다 */
    fun findBookablePage(
        keyword: String?,
        page: Int,
        size: Int,
    ): PageResult<BookableStopView> = TODO()

    /** 관리 대상이 아닌 정류장은 맵에 없다 */
    fun findInfoByIds(ids: Collection<UUID>): Map<UUID, ManagedStopInfo> = TODO()

    /** 정류장 지역에서 상위로 올라간 코드 목록(아래 → 위). 지역이 없으면 맵에 없다 */
    fun findRegionChains(ids: Collection<UUID>): Map<UUID, List<String>> = TODO()

    /** 현재 등급표에서 5자리 코드로 찾는다. 없는 코드는 맵에 없다 */
    fun findGradeCandidates(arsNos: Collection<String>): Map<String, List<GradeCandidate>> = TODO()
}
