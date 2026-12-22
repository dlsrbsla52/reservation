package com.media.bus.stop.grade.service

import com.media.bus.stop.grade.dto.GradePriceView
import com.media.bus.stop.grade.dto.StopUnitPrice
import com.media.bus.stop.grade.entity.enums.SalesGrade
import com.media.bus.stop.grade.repository.GradePriceRepository
import com.media.bus.stop.grade.repository.GradeTableRepository
import com.media.bus.stop.grade.repository.ManagedStopRepository
import com.media.bus.stop.repository.StopPriceRepository
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.math.BigDecimal
import java.time.Clock
import java.time.LocalDate
import java.time.ZoneId
import java.util.*

/** 등급별 월 단가의 등록·목록·삭제와 정류장 단가 조회. 오늘은 시계와 상관없이 한국 날짜다 */
@Service
class GradePriceService(
    private val gradePriceRepository: GradePriceRepository,
    private val stopPriceRepository: StopPriceRepository,
    private val managedStopRepository: ManagedStopRepository,
    private val gradeTableRepository: GradeTableRepository,
    private val clock: Clock = Clock.system(KST),
) {

    /** 모든 등급별 단가를 상태와 함께 준다. 등급마다 시작일이 오늘 이하인 것 중 가장 늦은 것이 CURRENT, 오늘 뒤는 SCHEDULED, 나머지는 SUPERSEDED다 */
    @Transactional(readOnly = true)
    fun findAll(): List<GradePriceView> = TODO()

    /** 오늘부터 시작하는 단가를 등록한다. 시작일이 어제 이전이거나 금액이 0 이하이거나 원 단위가 아니면 400 00260, 같은 등급과 시작일이 있으면 409 S0028이다 */
    @Transactional
    fun create(
        grade: SalesGrade,
        effectiveFrom: LocalDate,
        monthlyPrice: BigDecimal,
        adminId: UUID,
    ): GradePriceView = TODO()

    /** 시작일이 오늘 이후인 단가를 지우고 지운 값을 돌려준다. 없으면 404 S0030, 어제 이전에 시작했으면 409 S0029다 */
    @Transactional
    fun delete(id: UUID): GradePriceView = TODO()

    /** 기준일에 정류장마다 적용할 단가. 예외 단가가 먼저이고, 없으면 현재 등급표의 등급에 기준일에 적용되는 등급별 단가다. 둘 다 없으면 맵에 없다 */
    @Transactional(readOnly = true)
    fun findUnitPrices(stopIds: Collection<UUID>, baseDate: LocalDate): Map<UUID, StopUnitPrice> = TODO()

    private companion object {

        val KST: ZoneId = ZoneId.of("Asia/Seoul")
    }
}
