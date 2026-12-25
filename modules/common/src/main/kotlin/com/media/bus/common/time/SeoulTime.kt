package com.media.bus.common.time

import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.temporal.ChronoUnit

/** 업무 기준 시간대. */
val SEOUL_ZONE: ZoneId = ZoneId.of("Asia/Seoul")

/**
 * 서울 기준 현재 시각.
 *
 * DB의 시각 칸은 마이크로초까지만 담는다. 운영체제에 따라 나노초까지 나오는 값을 그대로 쓰면
 * 저장한 뒤 메모리의 값과 DB 값이 달라지므로 마이크로초로 맞춘다.
 */
fun seoulNow(): OffsetDateTime = OffsetDateTime.now(SEOUL_ZONE).truncatedTo(ChronoUnit.MICROS)
