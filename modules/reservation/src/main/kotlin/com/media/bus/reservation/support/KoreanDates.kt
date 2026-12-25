package com.media.bus.reservation.support

import com.media.bus.common.time.SEOUL_ZONE
import java.time.LocalDate
import java.time.OffsetDateTime

/** 이 날짜의 한국 0시 */
fun LocalDate.startOfDayKst(): OffsetDateTime = atStartOfDay(SEOUL_ZONE).toOffsetDateTime()
