package com.media.bus.stop.service

import com.media.bus.common.exceptions.BusinessException
import com.media.bus.common.exceptions.ServiceException
import com.media.bus.stop.client.SeoulBusApiClient
import com.media.bus.stop.dto.external.SeoulBusStopRow
import com.media.bus.stop.dto.response.StopBulkRegisterResult
import com.media.bus.stop.result.StopResult
import com.media.bus.stop.support.toLogLine
import org.slf4j.LoggerFactory
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.data.redis.core.script.RedisScript
import org.springframework.stereotype.Service
import java.time.Duration
import java.util.*

@Service
class StopRegisterService(
    private val seoulBusApiClient: SeoulBusApiClient,
    private val stopBulkPersistService: StopBulkPersistService,
    private val redisTemplate: StringRedisTemplate,
) {

    private val log = LoggerFactory.getLogger(javaClass)

    companion object {

        private const val LOCK_KEY = "stop:bulk-register:lock"

        private val LOCK_TTL: Duration = Duration.ofMinutes(30)

        private val RELEASE_SCRIPT: RedisScript<Long> = RedisScript.of(
            "if redis.call('get', KEYS[1]) == ARGV[1] then return redis.call('del', KEYS[1]) else return 0 end",
            Long::class.java,
        )
    }

    /** 공공 API 전체 정류소 일괄 등록 — **동시에 하나만 실행**한다. */
    fun registerAllFromPublicApi(): StopBulkRegisterResult {
        val token = UUID.randomUUID().toString()
        val acquired = redisTemplate.opsForValue().setIfAbsent(LOCK_KEY, token, LOCK_TTL) == true

        if (!acquired) {
            throw BusinessException(StopResult.BULK_REGISTER_IN_PROGRESS)
        }

        try {
            return runBulkRegister()
        } finally {
            releaseLock(token)
        }
    }

    /** 자기 락을 해제한다. 실패해도 적재 결과나 원래 예외를 가리지 않게 경고만 남긴다. */
    private fun releaseLock(token: String) {
        try {
            redisTemplate.execute(RELEASE_SCRIPT, listOf(LOCK_KEY), token)
        } catch (e: Exception) {
            log.warn("정류소 일괄 등록 락을 해제하지 못했습니다. 최대 {}분 동안 다시 실행할 수 없습니다", LOCK_TTL.toMinutes(), e)
        }
    }

    /** 서울 열린데이터광장 공공 API에서 전체 버스 정류소를 가져와 DB에 저장한다. */
    private fun runBulkRegister(): StopBulkRegisterResult {
        val totalCount = seoulBusApiClient.fetchTotalCount()
        val pageSize = seoulBusApiClient.pageSize
        log.info("서울 공공 API 전체 정류소 수: {}", totalCount)

        if (totalCount <= 0) {
            log.error("서울 공공 API의 전체 정류소 수가 0이라 일괄 등록을 멈춥니다")
            throw ServiceException(StopResult.SEOUL_API_INCOMPLETE)
        }

        var total = StopPagePersistResult(saved = 0, updated = 0, skipped = 0, failed = 0)

        for (start in generateSequence(1) { it + pageSize }.takeWhile { it <= totalCount }) {
            val end = minOf(start + pageSize - 1, totalCount)
            val rows = fetchPage(start, end, totalCount)
            val page = stopBulkPersistService.persistPage(rows)
            warnNewUnknownTypes(page.unknownTypes - total.unknownTypes.keys)
            total += page

            log.info(
                "진행: {}/{} — 신규 {}건, 업데이트 {}건, 변경없음 {}건, 거부 {}건",
                end,
                totalCount,
                page.saved,
                page.updated,
                page.skipped,
                page.failed,
            )
        }

        if (total.failed == total.total()) {
            log.error(
                "공공 API 정류소 행이 모두 거부돼 일괄 등록을 실패로 끝냅니다 — 거부: {}건, 전체: {}건. " +
                    "공공 API 칸(STOPS_NO·NODE_ID) 방향과 좌표·유형·이름 형식을 확인하십시오",
                total.failed,
                totalCount,
            )
            throw ServiceException(StopResult.BULK_REGISTER_ALL_REJECTED)
        }

        log.info(
            "일괄 등록 완료 — 저장: {}건, 업데이트: {}건, 건너뜀: {}건, 거부: {}건",
            total.saved,
            total.updated,
            total.skipped,
            total.failed,
        )

        return StopBulkRegisterResult(total.saved, total.updated, total.skipped, total.failed, totalCount)
    }

    /** 한 페이지를 가져온다. 비었거나 마지막이 아닌데 모자라면 S0031이고, 마지막 페이지가 일부 모자란 것은 경고만 남긴다. */
    private fun fetchPage(
        start: Int,
        end: Int,
        totalCount: Int,
    ): List<SeoulBusStopRow> {
        val rows = seoulBusApiClient.fetchStops(start, end)
        val expected = end - start + 1
        if (rows.size >= expected) return rows

        if (rows.isEmpty() || end < totalCount) {
            log.error("서울 공공 API 페이지가 모자라 일괄 등록을 멈춥니다 — 범위: {}~{}, 요청: {}건, 받음: {}건", start, end, expected, rows.size)
            throw ServiceException(StopResult.SEOUL_API_INCOMPLETE)
        }

        log.warn("서울 공공 API 마지막 페이지가 모자랍니다 — 범위: {}~{}, 요청: {}건, 받음: {}건", start, end, expected, rows.size)

        return rows
    }

    /** 이번 적재에서 처음 나온 모르는 유형을 유형마다 한 줄씩 남긴다. */
    private fun warnNewUnknownTypes(unknownTypes: Map<String, String>) {
        unknownTypes.forEach { (type, stopsNo) ->
            log.warn("모르는 정류소 유형이라 등록을 거부했습니다 — stopsType='{}', 첫 정류소 stopsNo={}", toLogLine(type), stopsNo)
        }
    }
}
