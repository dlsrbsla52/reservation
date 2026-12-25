package com.media.bus.stop.grade.service

import com.media.bus.common.exceptions.BusinessException
import com.media.bus.common.result.type.CommonResult
import com.media.bus.stop.grade.dto.BookingStopView
import com.media.bus.stop.grade.dto.StopConfirmValue
import com.media.bus.stop.grade.entity.enums.UnitPriceSource
import com.media.bus.stop.grade.repository.GradePriceRepository
import com.media.bus.stop.region.service.RegionService
import com.media.bus.stop.repository.StopPriceRepository
import com.media.bus.stop.repository.StopRepository
import com.media.bus.stop.service.StopService
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.LocalDate
import java.util.*

/** 부킹 화면과 확정에 쓰는 정류장 값을 한 번에 읽는 서비스. 단가 우선순위 규칙은 여기에만 둔다 */
@Service
class StopConfirmQueryService(
    private val stopRepository: StopRepository,
    private val stopPriceRepository: StopPriceRepository,
    private val gradePriceRepository: GradePriceRepository,
    private val managedStopQueryService: ManagedStopQueryService,
    private val regionService: RegionService,
) {

    /** 정류장 예외 단가가 먼저이고(등급이 없어도 준다), 없으면 지금 등급에 기준일에 적용되는 등급별 단가다. 없는 정류장은 맵에 없다 */
    @Transactional(readOnly = true)
    fun findConfirmValues(stopIds: Collection<UUID>, baseDate: LocalDate): Map<UUID, StopConfirmValue> {
        val ids = stopIds.toSet()
        if (ids.isEmpty()) return emptyMap()
        if (ids.size > StopService.MAX_BULK_LOOKUP_SIZE) throw BusinessException(CommonResult.VALIDATION_FAIL)

        val managed = managedStopQueryService.findGraded(ids)
        val regionNames = regionService.findFullNames(managed.values.mapNotNull { it.stop.regionCode })
        val stopPrices = stopPriceRepository.findUnitPriceMapByStopIds(ids)
        val gradePrices = gradePriceRepository.findPricesOn(managed.values.mapNotNull { it.grade }, baseDate)

        return stopRepository.findByIdIn(ids).associate { stop ->
            val id = stop.id.value
            val grade = managed[id]?.grade
            val stopPrice = stopPrices[id]
            val gradePrice = grade?.let(gradePrices::get)
            val source = when {
                stopPrice != null -> UnitPriceSource.STOP_PRICE
                gradePrice != null -> UnitPriceSource.GRADE_PRICE
                else -> null
            }

            id to StopConfirmValue(
                stopId = id,
                standardStopId = stop.stopId,
                arsNo = stop.arsNo,
                stopName = stop.stopName,
                grade = grade,
                regionName = managed[id]?.stop?.regionCode?.let(regionNames::get),
                unitPrice = stopPrice ?: gradePrice,
                unitPriceSource = source,
            )
        }
    }

    /** 부킹 목록과 상세에 붙일 표준 ID·좌표·지금 등급·지역 이름. 단가는 읽지 않는다. 없는 정류장은 맵에 없고 200곳을 넘으면 400이다 */
    @Transactional(readOnly = true)
    fun findBookingStops(stopIds: Collection<UUID>): Map<UUID, BookingStopView> {
        val ids = stopIds.toSet()
        if (ids.isEmpty()) return emptyMap()
        if (ids.size > StopService.MAX_BULK_LOOKUP_SIZE) throw BusinessException(CommonResult.VALIDATION_FAIL)

        val managed = managedStopQueryService.findGraded(ids)
        val regionNames = regionService.findFullNames(managed.values.mapNotNull { it.stop.regionCode })

        return stopRepository.findByIdIn(ids).associate { stop ->
            val graded = managed[stop.id.value]

            stop.id.value to BookingStopView(
                standardStopId = stop.stopId,
                xCrd = stop.xCrd.toPlainString(),
                yCrd = stop.yCrd.toPlainString(),
                grade = graded?.grade,
                regionName = graded?.stop?.regionCode?.let(regionNames::get),
            )
        }
    }
}
