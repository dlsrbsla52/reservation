package com.media.bus.stop.grade.service

import com.media.bus.common.web.wrapper.PageResult
import com.media.bus.stop.grade.dto.BookableStopView
import com.media.bus.stop.grade.dto.GradeCandidate
import com.media.bus.stop.grade.dto.ManagedStopInfo
import com.media.bus.stop.grade.dto.ManagedStopView
import com.media.bus.stop.grade.entity.enums.SalesGrade
import com.media.bus.stop.grade.repository.GradeTableRepository
import com.media.bus.stop.grade.repository.GradedManagedStop
import com.media.bus.stop.grade.repository.ManagedStopPage
import com.media.bus.stop.grade.repository.ManagedStopRepository
import com.media.bus.stop.region.service.RegionService
import com.media.bus.stop.support.StopPaging
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.util.*

/** 관리 대상 정류장 조회 서비스 */
@Service
class ManagedStopQueryService(
    private val managedStopRepository: ManagedStopRepository,
    private val gradeTableRepository: GradeTableRepository,
    private val regionService: RegionService,
) {

    @Transactional(readOnly = true)
    fun findPage(
        keyword: String?,
        grade: SalesGrade?,
        page: Int,
        size: Int,
    ): PageResult<ManagedStopView> {
        StopPaging.requireValid(keyword, page, size)
        val currentId = gradeTableRepository.findCurrentId()
        val result = managedStopRepository.findPage(currentId, StopPaging.normalizeKeyword(keyword), grade?.name, page, size)
        val regionNames = regionService.findFullNames(result.items.mapNotNull { it.regionCode })

        return page(result, page, size).map {
            ManagedStopView(
                stopId = it.stopPk,
                standardStopId = it.standardStopId,
                arsNo = it.arsNo,
                stopName = it.stopName,
                grade = it.grade?.let(SalesGrade::fromName),
                status = it.status,
                regionName = it.regionCode?.let(regionNames::get),
            )
        }
    }

    /** 부킹할 수 있는 정류장만 이름순으로 돌려준다 */
    @Transactional(readOnly = true)
    fun findBookablePage(
        keyword: String?,
        page: Int,
        size: Int,
    ): PageResult<BookableStopView> {
        StopPaging.requireValid(keyword, page, size)

        return page(managedStopRepository.findBookablePage(StopPaging.normalizeKeyword(keyword), page, size), page, size).map {
            BookableStopView(it.id, it.stopId, it.arsNo, it.stopName)
        }
    }

    /** 관리 대상이 아닌 정류장은 맵에 없다 */
    @Transactional(readOnly = true)
    fun findInfoByIds(ids: Collection<UUID>): Map<UUID, ManagedStopInfo> {
        if (ids.isEmpty()) return emptyMap()

        return findGraded(ids).mapValues { (_, graded) -> ManagedStopInfo(graded.grade, graded.stop.isBookable(graded.grade)) }
    }

    /** 관리 대상 정류장에 현재 등급표의 등급을 붙인다. 관리 대상이 아닌 정류장은 맵에 없다. 부르는 쪽의 트랜잭션 안에서 쓴다 */
    fun findGraded(ids: Collection<UUID>): Map<UUID, GradedManagedStop> {
        val managed = managedStopRepository.findByStopPks(ids)
        val grades = gradeTableRepository.findCurrentId()
            ?.let { gradeTableRepository.findGradesByManagedStopIds(it, managed.values.map { stop -> stop.id }) }
            .orEmpty()

        return managed.mapValues { (_, stop) -> GradedManagedStop(stop, grades[stop.id]?.let(SalesGrade::fromName)) }
    }

    /** 정류장 지역에서 상위로 올라간 코드 목록(아래 → 위). 지역이 없으면 맵에 없다 */
    @Transactional(readOnly = true)
    fun findRegionChains(ids: Collection<UUID>): Map<UUID, List<String>> {
        if (ids.isEmpty()) return emptyMap()

        val codes = regionCodes(ids)
        val chains = regionService.findChains(codes.values)

        return codes.mapValues { (_, code) -> chains[code].orEmpty() }
    }

    /** 정류장 지역 이름(목록의 regionName과 같은 글자). 지역이 없으면 맵에 없다 */
    @Transactional(readOnly = true)
    fun findRegionNames(ids: Collection<UUID>): Map<UUID, String> {
        if (ids.isEmpty()) return emptyMap()

        val codes = regionCodes(ids)
        val names = regionService.findFullNames(codes.values)

        return codes.mapNotNull { (pk, code) -> names[code]?.let { pk to it } }.toMap()
    }

    /** 현재 등급표에서 5자리 코드로 찾는다. 없는 코드는 맵에 없다 */
    @Transactional(readOnly = true)
    fun findGradeCandidates(arsNos: Collection<String>): Map<String, List<GradeCandidate>> {
        if (arsNos.isEmpty()) return emptyMap()

        val currentId = gradeTableRepository.findCurrentId() ?: return emptyMap()
        val lines = gradeTableRepository.findLinesByArsNos(currentId, arsNos)
        val stopPks = managedStopRepository.findStopPksByIds(lines.mapNotNull { it.managedStopId })

        return lines.groupBy({ it.arsNo }) {
            GradeCandidate(it.standardStopId, it.arsNo, it.stopName, it.managedStopId?.let(stopPks::get))
        }
    }

    private fun regionCodes(ids: Collection<UUID>): Map<UUID, String> =
        managedStopRepository.findByStopPks(ids).mapNotNull { (pk, stop) -> stop.regionCode?.let { pk to it } }.toMap()

    private fun <T> page(
        result: ManagedStopPage<T>,
        page: Int,
        size: Int,
    ) = PageResult(result.items, result.total, size, page)
}
