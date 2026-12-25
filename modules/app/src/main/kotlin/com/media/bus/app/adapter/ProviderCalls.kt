package com.media.bus.app.adapter

import com.media.bus.common.exceptions.BaseException
import com.media.bus.common.exceptions.BusinessException
import com.media.bus.common.exceptions.ServiceException
import com.media.bus.common.result.type.CommonResult
import io.github.resilience4j.bulkhead.BulkheadFullException

/** 제공 모듈 호출의 예외 변환. 4xx 예외는 그대로 넘기고 5xx 예외는 공통 오류로 바꾼다 */
internal inline fun <T> callProvider(block: () -> T): T =
    try {
        block()
    } catch (e: BulkheadFullException) {
        throw BusinessException(CommonResult.BULKHEAD_FULL, e)
    } catch (e: BaseException) {
        throw if (e.httpStatus.is5xxServerError) ServiceException(CommonResult.ERROR, e) else e
    }

/** 소비자가 문자열로 넘긴 코드값을 제공자 enum으로 바꾼다. */
internal inline fun <E> parseCode(raw: String, fromName: (String) -> E?): E =
    fromName(raw) ?: throw BusinessException(CommonResult.VALIDATION_FAIL)

/** [parseCode]의 선택 필터 버전. 비어 있으면 `null`(조건 없음). */
internal inline fun <E> parseOptionalCode(raw: String?, fromName: (String) -> E?): E? =
    raw?.takeIf { it.isNotBlank() }?.let { parseCode(it, fromName) }
