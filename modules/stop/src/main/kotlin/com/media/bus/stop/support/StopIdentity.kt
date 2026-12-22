package com.media.bus.stop.support

import com.media.bus.common.exceptions.BusinessException
import com.media.bus.stop.result.StopResult

/** 정류장 식별 값(9자리 표준 정류소 ID, 5자리 정류장 번호 ARS)의 형식 판별 */
object StopIdentity {

    const val STANDARD_STOP_ID_PATTERN = "[0-9]{9}"
    const val ARS_NO_PATTERN = "[0-9]{5}"

    private val STANDARD_STOP_ID = Regex(STANDARD_STOP_ID_PATTERN)
    private val ARS_NO = Regex(ARS_NO_PATTERN)
    private val FOUR_DIGITS = Regex("[0-9]{4}")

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

    /** 입력받은 정류장 번호를 정리한다. 비었거나 공백뿐이면 null, 아니면 앞뒤 공백을 뺀 값이 5자리여야 하고 아니면 400(S0019)이다. */
    fun normalizeArsNo(value: String?): String? = value?.trim()?.takeIf { it.isNotEmpty() }?.let(::requireArsNo)

    /** 파일에서 온 정류장 번호를 5자리로 맞춘다. 4자리는 앞에 0을 채우고 5자리는 그대로 두며, 그 밖의 값은 null이다. */
    fun normalizeGradeArsNo(value: String): String? {
        val trimmed = value.trim()

        return when {
            ARS_NO.matches(trimmed) -> trimmed
            FOUR_DIGITS.matches(trimmed) -> "0$trimmed"
            else -> null
        }
    }
}
