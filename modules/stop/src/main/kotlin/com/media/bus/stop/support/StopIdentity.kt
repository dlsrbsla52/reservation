package com.media.bus.stop.support

import com.media.bus.common.exceptions.BusinessException
import com.media.bus.stop.result.StopResult

/** 정류장 식별 값(9자리 표준 정류소 ID, 5자리 정류장 번호 ARS)의 형식 판별 */
object StopIdentity {

    private val STANDARD_STOP_ID = Regex("[0-9]{9}")
    private val ARS_NO = Regex("[0-9]{5}")

    /** 9자리 숫자인 표준 정류소 ID인지 확인한다. */
    fun isStandardStopId(value: String): Boolean = STANDARD_STOP_ID.matches(value)

    /** 5자리 숫자인 정류장 번호(ARS)인지 확인한다. */
    fun isArsNo(value: String): Boolean = ARS_NO.matches(value)

    /** 표준 정류소 ID 형식이 아니면 400(S0018)을 던진다. */
    fun requireStandardStopId(value: String): String {
        if (!isStandardStopId(value)) throw BusinessException(StopResult.INVALID_STANDARD_STOP_ID)
        return value
    }

    /** 정류장 번호(ARS) 형식이 아니면 400(S0019)을 던진다. */
    fun requireArsNo(value: String): String {
        if (!isArsNo(value)) throw BusinessException(StopResult.INVALID_ARS_NO)
        return value
    }
}
