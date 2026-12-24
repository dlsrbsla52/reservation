package com.media.bus.reservation.reservation.service

import com.media.bus.common.exceptions.BusinessException
import com.media.bus.common.result.type.CommonResult
import com.media.bus.common.web.wrapper.PageResult
import com.media.bus.reservation.reservation.dto.response.StopInfo
import com.media.bus.reservation.reservation.dto.response.StopName
import com.media.bus.reservation.reservation.port.StopLookupPort
import com.media.bus.reservation.reservation.result.ReservationResult
import io.github.resilience4j.bulkhead.BulkheadFullException
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import java.util.*

/** stop 모듈과의 연동을 담당하는 서비스. 판매용 조회는 실패를 그대로 던지고, 이름 조회는 실패하면 이름 없이 이어 간다 */
@Service
class StopResolutionService(
    private val stopLookupPort: StopLookupPort,
) {

    private val log = LoggerFactory.getLogger(javaClass)

    /** stopId(UUID pk)로 판매할 정류소를 조회한다. 없으면 R0012. */
    fun resolveStop(stopId: UUID): StopInfo = findStopsForSale(listOf(stopId))[stopId] ?: throw stopNotFound(stopId)

    /** 판매할 정류소들을 한 번의 포트 호출로 조회한다. 없는 정류소는 맵에 없고, 조회 실패는 그대로 던진다. */
    fun findStopsForSale(stopIds: Collection<UUID>): Map<UUID, StopInfo> =
        if (stopIds.isEmpty()) emptyMap() else stopLookupPort.findStopsForSale(stopIds).associateBy { it.id }

    /** 신청 묶음의 정류소를 한 번에 조회한다. 실패해도 던지지 않고 정류소마다 돌려줄 코드를 준다. 4xx는 그 코드, DB 자리가 없으면 00270, 그 밖에는 00100이다 */
    fun lookUpForSale(stopIds: Collection<UUID>): StopsForSale = try {
        StopsForSale.Found(findStopsForSale(stopIds))
    } catch (e: BulkheadFullException) {
        log.warn("[StopResolutionService] 동시 요청 한도 초과로 판매 정류소 조회 실패: requested={}", stopIds.size, e)
        StopsForSale.Failed(CommonResult.BULKHEAD_FULL)
    } catch (e: BusinessException) {
        log.warn("[StopResolutionService] 판매 정류소 조회가 거절됨: requested={}, code={}", stopIds.size, e.result.code, e)
        StopsForSale.Failed(e.result)
    } catch (e: Exception) {
        log.error("[StopResolutionService] 판매 정류소 조회 실패: requested={}", stopIds.size, e)
        StopsForSale.Failed(CommonResult.ERROR)
    }

    /** 없는 정류소를 로그에 남기고 던질 예외를 만든다. */
    fun stopNotFound(stopId: UUID): BusinessException {
        log.warn("[StopResolutionService] 존재하지 않는 정류소: stopId={}", stopId)

        return BusinessException(ReservationResult.STOP_NOT_FOUND)
    }

    /** 화면에 보여 줄 정류소 하나. 없거나 조회에 실패하면 null이다. */
    fun findStop(stopId: UUID): StopName? = resolveStops(setOf(stopId))[stopId]

    /** 목록의 각 줄에 정류소를 결합한다. 정류소는 한 번에 조회하고, 없거나 조회에 실패하면 null을 넘긴다. */
    fun <T, R> attachStops(
        page: PageResult<T>,
        stopIdOf: (T) -> UUID,
        attach: (T, StopName?) -> R,
    ): PageResult<R> {
        val stops = resolveStops(page.items.map(stopIdOf).toSet())

        return page.map { attach(it, stops[stopIdOf(it)]) }
    }

    /** 복수 stopId의 번호와 이름을 한 번의 포트 호출로 조회한다. */
    fun resolveStops(stopIds: Collection<UUID>): Map<UUID, StopName> {
        if (stopIds.isEmpty()) return emptyMap()

        return try {
            stopLookupPort.findStopNames(stopIds).associateBy { it.id }
        } catch (e: BusinessException) {
            log.warn(
                "[StopResolutionService] 일괄 정류소 조회 거절 — 빈 맵으로 fallback. requested={}, code={}",
                stopIds.size,
                e.result.code,
            )
            emptyMap()
        } catch (e: Exception) {
            log.error(
                "[StopResolutionService] 일괄 정류소 조회 실패 — 빈 맵으로 fallback. requested={}",
                stopIds.size,
                e,
            )
            emptyMap()
        }
    }
}
