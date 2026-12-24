package com.media.bus.stop.service

import com.media.bus.common.exceptions.BusinessException
import com.media.bus.common.persistence.SQLSTATE_UNIQUE_VIOLATION
import com.media.bus.common.persistence.flushTranslating
import com.media.bus.common.result.type.CommonResult
import com.media.bus.stop.dto.response.StopPriceResponse
import com.media.bus.stop.entity.StopPriceEntity
import com.media.bus.stop.entity.StopPriceHistoryEntity
import com.media.bus.stop.entity.enums.StopPriceChangeType
import com.media.bus.stop.guard.StopPriceCommandGuard
import com.media.bus.stop.repository.StopPriceRepository
import com.media.bus.stop.result.StopResult
import com.media.bus.stop.support.WholeWon
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.math.BigDecimal
import java.util.*

@Service
class StopPriceService(
    private val stopPriceRepository: StopPriceRepository,
    private val stopPriceCommandGuard: StopPriceCommandGuard,
) {

    private val log = LoggerFactory.getLogger(javaClass)

    /** 정류소 단가 조회. 등록된 단가가 없으면 null을 반환한다 (미등록 상태를 예외로 취급하지 않음). */
    @Transactional(readOnly = true)
    fun getPrice(stopId: UUID): StopPriceResponse? =
        stopPriceRepository.findByStopId(stopId)?.let(StopPriceResponse::of)

    /** 정류소 단가 신규 등록. 단가는 0보다 큰 정수 원이다. */
    @Transactional
    fun createPrice(
        stopId: UUID,
        unitPrice: BigDecimal,
        registeredById: UUID?,
    ): StopPriceResponse {
        requireWholeWon(unitPrice)
        stopPriceCommandGuard.validateStopExists(stopId)
        stopPriceCommandGuard.validateNotDuplicate(stopId)

        val entity = StopPriceEntity.create(stopId, unitPrice, registeredById)
        flushTranslating(SQLSTATE_UNIQUE_VIOLATION) { BusinessException(StopResult.STOP_PRICE_ALREADY_EXISTS) }
        StopPriceHistoryEntity.create(stopId, null, unitPrice, StopPriceChangeType.CREATE, registeredById)
        log.info("[StopPriceService] 정류소 단가 등록: stopId={}, registeredById={}", stopId, registeredById)

        return StopPriceResponse.of(entity)
    }

    /** 정류소 단가 수정. 단가는 0보다 큰 정수 원이다. 변경 전/후 단가를 이력에 함께 남긴다. */
    @Transactional
    fun updatePrice(
        stopId: UUID,
        unitPrice: BigDecimal,
        changedById: UUID?,
    ): StopPriceResponse {
        requireWholeWon(unitPrice)
        val entity = stopPriceCommandGuard.validateExists(stopId)
        val previousPrice = entity.unitPrice

        entity.updatePrice(unitPrice)
        StopPriceHistoryEntity.create(stopId, previousPrice, unitPrice, StopPriceChangeType.UPDATE, changedById)
        log.info("[StopPriceService] 정류소 단가 수정: stopId={}, changedById={}", stopId, changedById)

        return StopPriceResponse.of(entity)
    }

    /** 정류소 단가 삭제. 삭제 전 단가를 이력에 남긴 뒤 레코드를 제거한다. */
    @Transactional
    fun deletePrice(stopId: UUID, changedById: UUID?) {
        val entity = stopPriceCommandGuard.validateExists(stopId)
        val previousPrice = entity.unitPrice

        StopPriceHistoryEntity.create(stopId, previousPrice, null, StopPriceChangeType.DELETE, changedById)
        entity.delete()
        log.info("[StopPriceService] 정류소 단가 삭제: stopId={}, changedById={}", stopId, changedById)
    }

    /** 금액 규칙([WholeWon])에 맞지 않는 단가를 400으로 거절한다. */
    private fun requireWholeWon(unitPrice: BigDecimal) {
        if (!WholeWon.isValid(unitPrice)) throw BusinessException(CommonResult.VALIDATION_FAIL)
    }
}
