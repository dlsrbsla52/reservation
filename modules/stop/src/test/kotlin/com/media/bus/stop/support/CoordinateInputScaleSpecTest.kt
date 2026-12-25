package com.media.bus.stop.support

import com.media.bus.common.exceptions.BusinessException
import com.media.bus.stop.result.StopResult
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertTimeoutPreemptively
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.ValueSource
import java.math.BigDecimal
import java.time.Duration

/** 좌표 문자열의 소수 자릿수 상한(50)과 큰 지수 입력이 계산 없이 바로 끝나는지 확인한다 */
@DisplayName("좌표 입력의 소수 자릿수와 지수 제한")
class CoordinateInputScaleSpecTest {

    @ParameterizedTest
    @ValueSource(
        strings = [
            "1E-1000000", "1E-50000000", "1E-2147483647",
            "-1E-1000000", "-1E-50000000", "-1E-2147483647",
        ],
    )
    fun `소수 자릿수가 아주 큰 경도는 1초 안에 거절한다`(raw: String) {
        assertLongitudeRejected(raw)
    }

    @ParameterizedTest
    @ValueSource(
        strings = [
            "1E-1000000", "1E-50000000", "1E-2147483647",
            "-1E-1000000", "-1E-50000000", "-1E-2147483647",
        ],
    )
    fun `소수 자릿수가 아주 큰 위도는 1초 안에 거절한다`(raw: String) {
        assertLatitudeRejected(raw)
    }

    @Test
    fun `소수점 아래 숫자가 50개인 좌표는 받는다`() {
        val fraction = "1".repeat(MAX_INPUT_SCALE)

        assertLongitudeAccepted("127.$fraction", "127.1111111")
        assertLongitudeAccepted("-127.$fraction", "-127.1111111")
        assertLatitudeAccepted("37.$fraction", "37.1111111")
        assertLatitudeAccepted("-37.$fraction", "-37.1111111")
    }

    @Test
    fun `소수점 아래 숫자가 51개인 좌표는 거절한다`() {
        val fraction = "1".repeat(MAX_INPUT_SCALE + 1)

        assertLongitudeRejected("127.$fraction")
        assertLongitudeRejected("-127.$fraction")
        assertLatitudeRejected("37.$fraction")
        assertLatitudeRejected("-37.$fraction")
    }

    @ParameterizedTest
    @ValueSource(strings = ["1E-50", "-1E-50"])
    fun `지수 표기로 소수 자릿수가 50이면 받고 결과는 0이다`(raw: String) {
        assertLongitudeAccepted(raw, "0")
        assertLatitudeAccepted(raw, "0")
    }

    @ParameterizedTest
    @ValueSource(strings = ["1E-51", "-1E-51", "0E-51"])
    fun `지수 표기로 소수 자릿수가 51이면 값과 관계없이 거절한다`(raw: String) {
        assertLongitudeRejected(raw)
        assertLatitudeRejected(raw)
    }

    @ParameterizedTest
    @CsvSource(
        "1e2, 100",
        "1.27e2, 127",
        "12706276E-5, 127.06276",
        "127.0627647339, 127.0627647",
        "-127.5, -127.5",
    )
    fun `지금까지 받던 경도 표기는 그대로 받는다`(raw: String, expected: String) {
        assertLongitudeAccepted(raw, expected)
    }

    @ParameterizedTest
    @CsvSource(
        "3.7e1, 37",
        "3764726E-5, 37.64726",
        "37.6472686025, 37.6472686",
        "-37.5, -37.5",
    )
    fun `지금까지 받던 위도 표기는 그대로 받는다`(raw: String, expected: String) {
        assertLatitudeAccepted(raw, expected)
    }

    @ParameterizedTest
    @ValueSource(strings = ["1E50000000", "1E2147483647", "-1E2147483647"])
    fun `양의 큰 지수는 범위 밖으로 1초 안에 거절한다`(raw: String) {
        assertLongitudeRejected(raw)
        assertLatitudeRejected(raw)
    }

    @Test
    fun `값이 0이면 양의 큰 지수라도 1초 안에 0으로 받는다`() {
        assertLongitudeAccepted("0E2147483647", "0")
        assertLatitudeAccepted("0E2147483647", "0")
    }

    private fun assertLongitudeRejected(raw: String) =
        assertRejected(raw, StopResult.INVALID_LONGITUDE, Coordinate::parseLongitude, Coordinate::parseOrNullLongitude)

    private fun assertLatitudeRejected(raw: String) =
        assertRejected(raw, StopResult.INVALID_LATITUDE, Coordinate::parseLatitude, Coordinate::parseOrNullLatitude)

    private fun assertLongitudeAccepted(
        raw: String,
        expected: String,
    ) = assertAccepted(raw, expected, Coordinate::parseLongitude, Coordinate::parseOrNullLongitude)

    private fun assertLatitudeAccepted(
        raw: String,
        expected: String,
    ) = assertAccepted(raw, expected, Coordinate::parseLatitude, Coordinate::parseOrNullLatitude)

    private fun assertRejected(
        raw: String,
        expected: StopResult,
        parse: (String) -> BigDecimal,
        parseOrNull: (String?) -> BigDecimal?,
    ) {
        assertTimeoutPreemptively(TIME_LIMIT) {
            assertThatThrownBy { parse(raw) }
                .isInstanceOf(BusinessException::class.java)
                .extracting("result")
                .isEqualTo(expected)
        }
        val parsed = assertTimeoutPreemptively(TIME_LIMIT) { parseOrNull(raw) }

        assertThat(parsed).isNull()
    }

    private fun assertAccepted(
        raw: String,
        expected: String,
        parse: (String) -> BigDecimal,
        parseOrNull: (String?) -> BigDecimal?,
    ) {
        val normalized = BigDecimal(expected).setScale(RESULT_SCALE)
        val parsed = assertTimeoutPreemptively(TIME_LIMIT) { parse(raw) }
        val parsedOrNull = assertTimeoutPreemptively(TIME_LIMIT) { parseOrNull(raw) }

        assertThat(parsed).isEqualTo(normalized)
        assertThat(parsedOrNull).isEqualTo(normalized)
    }

    private companion object {

        const val MAX_INPUT_SCALE = 50
        const val RESULT_SCALE = 7
        val TIME_LIMIT: Duration = Duration.ofSeconds(1)
    }
}
