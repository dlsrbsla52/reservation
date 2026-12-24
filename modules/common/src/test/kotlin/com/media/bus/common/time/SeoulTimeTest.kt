package com.media.bus.common.time

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import java.time.Instant
import java.time.ZoneOffset
import java.time.temporal.ChronoUnit

@DisplayName("서울 기준 시각")
class SeoulTimeTest {

    @Test
    fun `현재 시각을 서울 시간대로 돌려준다`() {
        val before = Instant.now().truncatedTo(ChronoUnit.MICROS)

        val now = seoulNow()

        assertThat(now.offset).isEqualTo(ZoneOffset.ofHours(9))
        assertThat(now.toInstant()).isBetween(before, Instant.now())
    }

    @Test
    fun `DB에 담을 수 있는 마이크로초까지만 담는다`() {
        assertThat(seoulNow().nano % 1_000).isZero()
    }
}
