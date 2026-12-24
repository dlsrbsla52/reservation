package com.media.bus.common.web.wrapper

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource

@DisplayName("PageWindow — 페이지 범위")
class PageWindowTest {

    @ParameterizedTest
    @CsvSource(
        "0, 20, 0, 20",
        "3, 100, 3, 100",
        "-1, 20, 0, 20",
        "0, 0, 0, 1",
        "0, -5, 0, 1",
        "0, 101, 0, 100",
    )
    fun `범위를 벗어난 페이지 번호와 크기를 보정한다`(
        page: Int,
        size: Int,
        expectedPage: Int,
        expectedSize: Int,
    ) {
        assertThat(PageWindow.of(page, size)).isEqualTo(PageWindow(expectedPage, expectedSize))
    }

    @Test
    fun `건너뛸 행 수는 페이지 번호가 커도 넘치지 않는다`() {
        assertThat(PageWindow.of(2, 20).offset).isEqualTo(40L)
        assertThat(PageWindow.of(Int.MAX_VALUE, 100).offset).isEqualTo(214_748_364_700L)
    }
}
