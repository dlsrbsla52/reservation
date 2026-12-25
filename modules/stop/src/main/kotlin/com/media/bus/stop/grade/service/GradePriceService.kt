package com.media.bus.stop.grade.service

import com.media.bus.common.exceptions.BusinessException
import com.media.bus.common.persistence.SQLSTATE_UNIQUE_VIOLATION
import com.media.bus.common.persistence.flushTranslating
import com.media.bus.common.result.type.CommonResult
import com.media.bus.common.time.SEOUL_ZONE
import com.media.bus.stop.grade.dto.GradePriceView
import com.media.bus.stop.grade.entity.GradePriceEntity
import com.media.bus.stop.grade.entity.enums.GradePriceState
import com.media.bus.stop.grade.entity.enums.SalesGrade
import com.media.bus.stop.grade.repository.GradePriceRepository
import com.media.bus.stop.grade.repository.effectiveOn
import com.media.bus.stop.result.StopResult
import com.media.bus.stop.support.WholeWon
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.math.BigDecimal
import java.time.Clock
import java.time.LocalDate
import java.util.*

/** 등급별 월 단가의 등록·목록·삭제. 오늘은 시계와 상관없이 한국 날짜다 */
@Service
class GradePriceService(
    private val gradePriceRepository: GradePriceRepository,
    private val clock: Clock = Clock.system(SEOUL_ZONE),
) {

    private val log = LoggerFactory.getLogger(javaClass)

    /** 모든 등급별 단가를 상태와 함께 준다. 등급마다 시작일이 오늘 이하인 것 중 가장 늦은 것이 CURRENT, 오늘 뒤는 SCHEDULED, 나머지는 SUPERSEDED다 */
    @Transactional(readOnly = true)
    fun findAll(): List<GradePriceView> {
        val today = today()
        val prices = gradePriceRepository.findAll()
        val currentIds = prices.effectiveOn(today).values.map { it.id.value }.toSet()

        return prices.map { price ->
            val state = when {
                price.effectiveFrom > today -> GradePriceState.SCHEDULED
                price.id.value in currentIds -> GradePriceState.CURRENT
                else -> GradePriceState.SUPERSEDED
            }

            toView(price, state)
        }
    }

    /** 오늘부터 시작하는 단가를 등록한다. 시작일이 어제 이전이거나 금액이 WholeWon 규칙에 어긋나면 400 00260, 같은 등급과 시작일이 있으면 409 S0028이다 */
    @Transactional
    fun create(
        grade: SalesGrade,
        effectiveFrom: LocalDate,
        monthlyPrice: BigDecimal,
        adminId: UUID,
    ): GradePriceView {
        val today = today()
        if (!WholeWon.isValid(monthlyPrice) || effectiveFrom < today) throw BusinessException(CommonResult.VALIDATION_FAIL)

        val created = GradePriceEntity.create(grade, effectiveFrom, monthlyPrice, adminId)
        flushNew(grade, effectiveFrom)
        log.info("[GradePriceService] 등급별 단가 등록: id={}, grade={}, effectiveFrom={}", created.id.value, grade, effectiveFrom)

        return toView(created, startedState(effectiveFrom, today))
    }

    /** 시작일이 오늘 이후인 단가를 지우고 지운 값을 돌려준다. 없으면 404 S0030, 어제 이전에 시작했으면 409 S0029다 */
    @Transactional
    fun delete(id: UUID): GradePriceView {
        val price = gradePriceRepository.findForUpdate(id) ?: throw BusinessException(StopResult.GRADE_PRICE_NOT_FOUND)
        val today = today()
        if (price.effectiveFrom < today) throw BusinessException(StopResult.GRADE_PRICE_ALREADY_STARTED)

        val deleted = toView(price, startedState(price.effectiveFrom, today))
        price.delete()
        log.info("[GradePriceService] 등급별 단가 삭제: id={}, grade={}, effectiveFrom={}", id, deleted.grade, deleted.effectiveFrom)

        return deleted
    }

    /** 다른 요청이 같은 등급과 시작일을 먼저 저장했으면 유니크 위반을 S0028로 바꾼다 */
    private fun flushNew(grade: SalesGrade, effectiveFrom: LocalDate) {
        flushTranslating(SQLSTATE_UNIQUE_VIOLATION) {
            log.info("[GradePriceService] 같은 등급과 시작일의 단가가 있음: grade={}, effectiveFrom={}", grade, effectiveFrom)
            BusinessException(StopResult.GRADE_PRICE_DUPLICATED)
        }
    }

    /** 시작일이 오늘 이후인 단가의 상태. 같은 등급과 시작일은 하나뿐이라 오늘 시작하는 단가가 적용 중이다 */
    private fun startedState(effectiveFrom: LocalDate, today: LocalDate): GradePriceState =
        if (effectiveFrom > today) GradePriceState.SCHEDULED else GradePriceState.CURRENT

    private fun today(): LocalDate = LocalDate.ofInstant(clock.instant(), SEOUL_ZONE)

    private fun toView(price: GradePriceEntity, state: GradePriceState) = GradePriceView(
        id = price.id.value,
        grade = price.grade,
        effectiveFrom = price.effectiveFrom,
        monthlyPrice = price.monthlyPrice,
        state = state,
        createdBy = price.createdBy,
        createdAt = price.createdAt,
    )
}
