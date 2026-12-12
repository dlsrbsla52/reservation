package com.media.bus.reservation.support

/** 변경 전후 값. 관리자가 무엇을 바꿨는지 감사 로그에 남기는 데 쓴다. */
data class ValueChange(
    val before: Map<String, String?>,
    val after: Map<String, String?>,
)
