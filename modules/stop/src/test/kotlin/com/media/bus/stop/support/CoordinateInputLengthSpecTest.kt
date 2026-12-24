package com.media.bus.stop.support

import com.media.bus.common.exceptions.BusinessException
import com.media.bus.stop.result.StopResult
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.catchThrowable
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertTimeoutPreemptively
import java.math.BigDecimal
import java.time.Duration

/** 좌표 문자열의 길이 상한(앞뒤 공백을 빼고 100자)과 아주 긴 입력이 바로 거절되는지 확인한다 */
@DisplayName("좌표 입력의 길이 제한")
class CoordinateInputLengthSpecTest {

    @Test
    fun `숫자 50만 자인 정수는 1초 안에 거절한다`() {
        assertLongitudeRejected("1".repeat(HUGE_LENGTH))
        assertLatitudeRejected("1".repeat(HUGE_LENGTH))
    }

    @Test
    fun `소수점 아래가 50만 자인 좌표는 1초 안에 거절한다`() {
        assertLongitudeRejected("127." + "1".repeat(HUGE_LENGTH))
        assertLatitudeRejected("37." + "1".repeat(HUGE_LENGTH))
    }

    @Test
    fun `앞에 0을 50만 자 채운 좌표는 1초 안에 거절한다`() {
        assertLongitudeRejected("0".repeat(HUGE_LENGTH) + "127.0")
        assertLatitudeRejected("0".repeat(HUGE_LENGTH) + "37.5")
    }

    @Test
    fun `길이가 100자인 좌표는 받는다`() {
        assertLongitudeAccepted("127.0".padStart(MAX_LENGTH, '0'), "127")
        assertLatitudeAccepted("37.5".padStart(MAX_LENGTH, '0'), "37.5")
    }

    @Test
    fun `길이가 101자인 좌표는 거절한다`() {
        assertLongitudeRejected("127.0".padStart(MAX_LENGTH + 1, '0'))
        assertLatitudeRejected("37.5".padStart(MAX_LENGTH + 1, '0'))
    }

    @Test
    fun `앞뒤 공백은 길이에 세지 않는다`() {
        val blank = " ".repeat(MAX_LENGTH)

        assertLongitudeAccepted("${blank}127.0$blank", "127")
        assertLatitudeAccepted("${blank}37.5$blank", "37.5")
        assertLongitudeAccepted(blank + "127.0".padStart(MAX_LENGTH, '0') + blank, "127")
        assertLatitudeAccepted(blank + "37.5".padStart(MAX_LENGTH, '0') + blank, "37.5")
    }

    @Test
    fun `평소 좌표 표기는 그대로 받는다`() {
        assertLongitudeAccepted("127", "127")
        assertLongitudeAccepted("127.0123456", "127.0123456")
        assertLongitudeAccepted("127.0123456789", "127.0123457")
        assertLongitudeAccepted("-127.5", "-127.5")
        assertLatitudeAccepted("37", "37")
        assertLatitudeAccepted("37.0123456", "37.0123456")
        assertLatitudeAccepted("37.0123456789", "37.0123457")
        assertLatitudeAccepted("-37.5", "-37.5")
    }

    private fun assertLongitudeRejected(raw: String) =
        assertRejected(raw, StopResult.INVALID_LONGITUDE, Coordinate::parseLongitude, Coordinate::parseOrNullLongitude)

    private fun assertLatitudeRejected(raw: String) =
        assertRejected(raw, StopResult.INVALID_LATITUDE, Coordinate::parseLatitude, Coordinate::parseOrNullLatitude)

    private fun assertLongitudeAccepted(raw: String, expected: String) =
        assertAccepted(raw, expected, Coordinate::parseLongitude, Coordinate::parseOrNullLongitude)

    private fun assertLatitudeAccepted(raw: String, expected: String) =
        assertAccepted(raw, expected, Coordinate::parseLatitude, Coordinate::parseOrNullLatitude)

    private fun assertRejected(
        raw: String,
        expected: StopResult,
        parse: (String) -> BigDecimal,
        parseOrNull: (String?) -> BigDecimal?,
    ) {
        val thrown = assertTimeoutPreemptively(TIME_LIMIT) { catchThrowable { parse(raw) } }
        val parsedIsNull = assertTimeoutPreemptively(TIME_LIMIT) { parseOrNull(raw) == null }

        assertThat(thrown).isInstanceOf(BusinessException::class.java)
        assertThat((thrown as BusinessException).result).isEqualTo(expected)
        assertThat(parsedIsNull).isTrue()
    }

    private fun assertAccepted(
        raw: String,
        expected: String,
        parse: (String) -> BigDecimal,
        parseOrNull: (String?) -> BigDecimal?,
    ) {
        assertThat(parse(raw)).isEqualByComparingTo(expected)
        assertThat(parseOrNull(raw)).isEqualByComparingTo(expected)
    }

    private companion object {

        const val MAX_LENGTH = 100
        const val HUGE_LENGTH = 500_000
        val TIME_LIMIT: Duration = Duration.ofSeconds(1)
    }
}
