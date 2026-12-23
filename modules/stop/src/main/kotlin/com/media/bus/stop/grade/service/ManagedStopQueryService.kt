package com.media.bus.stop.grade.service

import com.media.bus.common.exceptions.BusinessException
import com.media.bus.common.web.wrapper.PageResult
import com.media.bus.stop.grade.dto.BookableStopView
import com.media.bus.stop.grade.dto.GradeCandidate
import com.media.bus.stop.grade.dto.ManagedStopInfo
import com.media.bus.stop.grade.dto.ManagedStopView
import com.media.bus.stop.grade.entity.enums.ManagedStopStatus
import com.media.bus.stop.grade.entity.enums.SalesGrade
import com.media.bus.stop.grade.repository.GradeTableRepository
import com.media.bus.stop.grade.repository.ManagedStopPage
import com.media.bus.stop.grade.repository.ManagedStopRepository
import com.media.bus.stop.region.entity.RegionEntity
import com.media.bus.stop.region.repository.RegionRepository
import com.media.bus.stop.result.StopResult
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.util.*

/** 관리 대상 정류장 조회 서비스 */
@Service
class ManagedStopQueryService(
    private val managedStopRepository: ManagedStopRepository,
    private val gradeTableRepository: GradeTableRepository,
    private val regionRepository: RegionRepository,
) {

    @Transactional(readOnly = true)
    fun findPage(
        keyword: String?,
        grade: SalesGrade?,
        page: Int,
        size: Int,
    ): PageResult<ManagedStopView> {
        requireValidPage(keyword, page, size)
        val result = managedStopRepository.findPage(gradeTableRepository.findCurrentId(), normalize(keyword), grade?.name, page, size)
        val regionNames = regionNames(result.items.mapNotNull { it.regionCode })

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
        requireValidPage(keyword, page, size)
        val currentId = gradeTableRepository.findCurrentId() ?: return PageResult(emptyList(), 0L, size, page)

        return page(managedStopRepository.findBookablePage(currentId, normalize(keyword), page, size), page, size).map {
            BookableStopView(it.stopPk, it.standardStopId, it.arsNo, it.stopName)
        }
    }

    /** 관리 대상이 아닌 정류장은 맵에 없다 */
    @Transactional(readOnly = true)
    fun findInfoByIds(ids: Collection<UUID>): Map<UUID, ManagedStopInfo> {
        if (ids.isEmpty()) return emptyMap()

        val managed = managedStopRepository.findByStopPks(ids)
        val currentId = gradeTableRepository.findCurrentId()
        val grades = if (currentId == null) {
            emptyMap()
        } else {
            gradeTableRepository.findGradesByManagedStopIds(currentId, managed.values.map { it.id })
        }

        return managed.mapValues { (_, record) ->
            val grade = grades[record.id]?.let(SalesGrade::fromName)

            ManagedStopInfo(grade = grade, bookable = grade != null && record.status == ManagedStopStatus.ACTIVE)
        }
    }

    /** 정류장 지역에서 상위로 올라간 코드 목록(아래 → 위). 지역이 없으면 맵에 없다 */
    @Transactional(readOnly = true)
    fun findRegionChains(ids: Collection<UUID>): Map<UUID, List<String>> {
        if (ids.isEmpty()) return emptyMap()

        val codes = managedStopRepository.findByStopPks(ids).mapNotNull { (pk, record) -> record.regionCode?.let { pk to it } }.toMap()
        val regions = loadRegions(codes.values.toSet())

        return codes.mapValues { (_, code) -> chain(code, regions).map { it.code } }
    }

    /** 정류장 지역 이름(목록의 regionName과 같은 글자). 지역이 없으면 맵에 없다 */
    @Transactional(readOnly = true)
    fun findRegionNames(ids: Collection<UUID>): Map<UUID, String> {
        if (ids.isEmpty()) return emptyMap()

        val codes = managedStopRepository.findByStopPks(ids).mapNotNull { (pk, record) -> record.regionCode?.let { pk to it } }.toMap()
        val names = regionNames(codes.values)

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

    private fun requireValidPage(
        keyword: String?,
        page: Int,
        size: Int,
    ) {
        if (page < 0 || size !in 1..MAX_PAGE_SIZE || (keyword?.length ?: 0) > MAX_KEYWORD_LENGTH) {
            throw BusinessException(StopResult.INVALID_PAGE_REQUEST)
        }
    }

    private fun page(
        result: ManagedStopPage,
        page: Int,
        size: Int,
    ) = PageResult(result.items, result.total, size, page)

    private fun normalize(keyword: String?): String? = keyword?.trim()?.takeIf { it.isNotEmpty() }

    /** 지역 이름을 "경기도 수원시"처럼 상위부터 붙여 코드별로 돌려준다 */
    private fun regionNames(codes: Collection<String>): Map<String, String> {
        val regions = loadRegions(codes.toSet())

        return codes.toSet().associateWith { code -> chain(code, regions).reversed().joinToString(" ") { it.name } }
    }

    private fun chain(code: String, regions: Map<String, RegionEntity>): List<RegionEntity> =
        generateSequence(regions[code]) { it.parentCode?.let(regions::get) }.toList()

    /** 코드와 그 상위 지역을 한 단계씩 묶음으로 읽는다 */
    private fun loadRegions(codes: Set<String>): Map<String, RegionEntity> {
        val loaded = mutableMapOf<String, RegionEntity>()
        var pending = codes

        while (pending.isNotEmpty()) {
            val found = regionRepository.findByCodes(pending)
            found.forEach { loaded[it.code] = it }
            pending = found.mapNotNull { it.parentCode }.filter { it !in loaded }.toSet()
        }

        return loaded
    }

    private companion object {

        const val MAX_PAGE_SIZE = 100
        const val MAX_KEYWORD_LENGTH = 200
    }
}
