package com.media.bus.stop.grade.entity.enums

import com.media.bus.common.entity.common.BaseEnum

/** 등급표 적용을 막는 오류 종류 */
enum class GradeErrorType(
    override val displayName: String,
) : BaseEnum {
    ROW_COUNT_MISMATCH("밝힌 줄 수와 다름"),
    INVALID_STOP_ID("정류장 ID 형식이 다름"),
    INVALID_ARS_NO("정류장 코드 형식이 다름"),
    UNKNOWN_GRADE("알 수 없는 등급"),
    DUPLICATED_STOP_ID("같은 정류장 ID가 두 번 나옴"),
    ;

    companion object {

        fun fromName(name: String): GradeErrorType? = BaseEnum.fromName<GradeErrorType>(name)
    }
}
