package com.media.bus.reservation.support

import com.media.bus.common.time.SEOUL_ZONE
import java.time.LocalDate
import java.time.OffsetDateTime

/** 이 날짜의 한국 0시 */
fun LocalDate.startOfDayKst(): OffsetDateTime = atStartOfDay(SEOUL_ZONE).toOffsetDateTime()

/** 이 종료 일시까지인 기간의 마지막 한국 날짜. 1초 전의 날짜라 다음 날 0시에 끝나도 하루 늦게 나오지 않는다 */
fun OffsetDateTime.lastDayKst(): LocalDate = minusSeconds(1).atZoneSameInstant(SEOUL_ZONE).toLocalDate()
