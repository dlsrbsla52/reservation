package com.media.bus.campaign.report.kit

import com.media.bus.campaign.result.CampaignResult
import com.media.bus.common.exceptions.BusinessException
import com.media.bus.common.result.Result
import com.media.bus.common.test.LogCapture
import org.apache.logging.log4j.Level
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.ValueSource
import org.springframework.http.HttpStatus
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper
import java.math.BigDecimal
import java.time.OffsetDateTime

/** 키트 설정 변환기의 거절 코드·경계값·금액 생략·거절 로그 완료 조건 */
@DisplayName("키트 설정 변환기 완료 조건")
class KitConfigMapperSpecTest {

    private val mapper = JsonMapper.builder().build()

    private val stopA = ReportStopSnapshot(
        stopId = "190000001",
        arsNo = "90001",
        name = "가상 정류장 A",
        xCrd = BigDecimal("127.0012345"),
        yCrd = BigDecimal("37.5012345"),
        free = false,
        arsSharedWithOtherStop = false,
    )

    private val stopB = stopA.copy(
        stopId = "190000002",
        arsNo = "90002",
        name = "가상 정류장 B",
        xCrd = BigDecimal("127.0023456"),
        yCrd = BigDecimal("37.5023456"),
    )

    private val snapshot = ReportBundleSnapshot(
        customer = "가상의원",
        address = "서울특별시 가상구 예시로 1",
        hospitalLatitude = BigDecimal("37.6543217"),
        hospitalLongitude = BigDecimal("127.1234567"),
        exposureStartAt = OffsetDateTime.parse("2027-01-01T00:00:00+09:00"),
        exposureEndAt = OffsetDateTime.parse("2028-03-01T00:00:00+09:00"),
        billableMonths = 11,
        bonusMonths = 3,
        paidSaleTotal = BigDecimal("1728390"),
        customerNote = "예시 비고",
        stops = listOf(stopA, stopB),
        lifepopStopIds = null,
    )

    private val allFree = snapshot.copy(stops = listOf(stopA.copy(free = true), stopB.copy(free = true)))

    @Test
    fun `ARS가 없는 정류장은 G0003으로 거절한다`() {
        val withoutArs = snapshot.copy(stops = listOf(stopA, stopB.copy(arsNo = null)))

        assertThat(reject(withoutArs).result).isEqualTo(CampaignResult.KIT_INVALID_ARS)
    }

    @Test
    fun `ARS가 없는 정류장이 여럿이어도 ARS 공유가 아니라 G0003으로 거절한다`() {
        val withoutArs = snapshot.copy(stops = listOf(stopA.copy(arsNo = null), stopB.copy(arsNo = null)))

        assertThat(reject(withoutArs).result).isEqualTo(CampaignResult.KIT_INVALID_ARS)
    }

    @Test
    fun `새 결과 코드는 G0016과 G0017이고 400이다`() {
        assertThat(CampaignResult.KIT_INVALID_HOSPITAL_COORDINATE.code).isEqualTo("G0016")
        assertThat(CampaignResult.KIT_INVALID_HOSPITAL_COORDINATE.httpStatus()).isEqualTo(HttpStatus.BAD_REQUEST)
        assertThat(CampaignResult.KIT_FEE_WITHOUT_PAID_STOP.code).isEqualTo("G0017")
        assertThat(CampaignResult.KIT_FEE_WITHOUT_PAID_STOP.httpStatus()).isEqualTo(HttpStatus.BAD_REQUEST)
    }

    @ParameterizedTest
    @CsvSource("33, 127.1234567", "39, 127.1234567", "37.6543217, 124", "37.6543217, 132", "33, 124", "39, 132")
    fun `병원 좌표가 국내 범위의 경계값이면 받는다`(latitude: BigDecimal, longitude: BigDecimal) {
        val config = KitConfigMapper.toKitConfig(snapshot.copy(hospitalLatitude = latitude, hospitalLongitude = longitude))

        assertThat(config.hospitalLatlng).containsExactly(latitude.toDouble(), longitude.toDouble())
    }

    @ParameterizedTest
    @CsvSource("33, 127.1234567", "39, 127.1234567", "37.6543217, 124", "37.6543217, 132", "33, 124", "39, 132")
    fun `정류장 좌표가 국내 범위의 경계값이면 받는다`(latitude: BigDecimal, longitude: BigDecimal) {
        val edge = stopB.copy(xCrd = longitude, yCrd = latitude)

        val config = KitConfigMapper.toKitConfig(snapshot.copy(stops = listOf(stopA, edge)))

        assertThat(config.stops[1].latlng).containsExactly(latitude.toDouble(), longitude.toDouble())
    }

    @ParameterizedTest
    @CsvSource(
        "32.9999999, 127.1234567",
        "39.0000001, 127.1234567",
        "37.6543217, 123.9999999",
        "37.6543217, 132.0000001",
    )
    fun `병원 좌표가 경계를 벗어나면 G0016으로 거절하고 로그에 좌표값 없이 hospital을 남긴다`(latitude: BigDecimal, longitude: BigDecimal) {
        val outside = snapshot.copy(hospitalLatitude = latitude, hospitalLongitude = longitude)

        val rejection = reject(outside)

        assertThat(rejection.result).isEqualTo(CampaignResult.KIT_INVALID_HOSPITAL_COORDINATE)
        assertThat(rejection.warnings).contains("hospital")
        assertNoPersonalData(rejection, outside)
    }

    @ParameterizedTest
    @CsvSource(
        "32.9999999, 127.1234567",
        "39.0000001, 127.1234567",
        "37.6543217, 123.9999999",
        "37.6543217, 132.0000001",
    )
    fun `정류장 좌표가 경계를 벗어나면 G0005로 거절한다`(latitude: BigDecimal, longitude: BigDecimal) {
        val outside = stopB.copy(xCrd = longitude, yCrd = latitude)

        assertThat(reject(snapshot.copy(stops = listOf(stopA, outside))).result).isEqualTo(CampaignResult.KIT_INVALID_COORDINATE)
    }

    @ParameterizedTest
    @ValueSource(strings = ["0.01", "1", "14", "1728390"])
    fun `모두 무상인데 금액이 0보다 크면 G0017로 거절한다`(amount: BigDecimal) {
        assertThat(reject(allFree.copy(paidSaleTotal = amount)).result).isEqualTo(CampaignResult.KIT_FEE_WITHOUT_PAID_STOP)
    }

    @ParameterizedTest
    @CsvSource(value = ["NULL", "0", "0.00"], nullValues = ["NULL"])
    fun `모두 무상이고 금액이 없거나 0이면 받고 금액 키를 뺀다`(amount: BigDecimal?) {
        assertNoFeeKeys(contractJson(allFree.copy(paidSaleTotal = amount)))
    }

    @Test
    fun `유료 정류장이 하나라도 있으면 금액을 받는다`() {
        val oneFree = snapshot.copy(stops = listOf(stopA.copy(free = true), stopB))

        assertThat(contractJson(oneFree).get("total").asLong()).isEqualTo(1728390)
    }

    @ParameterizedTest
    @ValueSource(strings = ["0", "0.00", "1", "13", "13.99"])
    fun `금액이 0이거나 노출 개월 수보다 작으면 monthly_fee와 total을 함께 뺀다`(amount: BigDecimal) {
        assertNoFeeKeys(contractJson(snapshot.copy(paidSaleTotal = amount)))
    }

    @ParameterizedTest
    @CsvSource("14, 1, 14", "27, 1, 27", "28, 2, 28")
    fun `금액이 노출 개월 수 이상이면 monthly_fee와 total을 함께 넣는다`(
        amount: BigDecimal,
        monthlyFee: Long,
        total: Long,
    ) {
        val contract = contractJson(snapshot.copy(paidSaleTotal = amount))

        assertThat(contract.get("monthly_fee").asLong()).isEqualTo(monthlyFee)
        assertThat(contract.get("total").asLong()).isEqualTo(total)
    }

    @ParameterizedTest
    @CsvSource(
        "2028-02-29T00:00:01+09:00, 20280229",
        "2028-02-29T09:30:00+09:00, 20280229",
        "2028-02-29T23:59:59+09:00, 20280229",
        "2028-02-28T15:00:01Z, 20280229",
        "2028-02-29T14:59:59Z, 20280229",
        "2028-02-29T15:00:00Z, 20280229",
        "2028-03-01T00:00:00+09:00, 20280229",
        "2028-03-01T00:00:00Z, 20280301",
    )
    fun `노출 종료가 서울 자정이면 전날이 마지막 날이고 아니면 그날이 마지막 날이다`(exposureEndAt: OffsetDateTime, lastDay: String) {
        val contract = contractJson(snapshot.copy(exposureEndAt = exposureEndAt))

        assertThat(contract.get("end").asString()).isEqualTo(lastDay)
    }

    @ParameterizedTest
    @ValueSource(strings = ["", " ", "   "])
    fun `주소가 있어도 고객 이름이 비면 G0009로 거절한다`(customer: String) {
        val blank = snapshot.copy(customer = customer)

        val rejection = reject(blank)

        assertThat(rejection.result).isEqualTo(CampaignResult.KIT_CUSTOMER_REQUIRED)
        assertNoPersonalData(rejection, blank)
    }

    @Test
    fun `표준 정류소 ID 형식이 아니면 로그에 그 정류장 ID를 남긴다`() {
        val invalid = snapshot.copy(stops = listOf(stopA, stopB.copy(stopId = "19000077")))

        assertStopLogged(invalid, CampaignResult.KIT_INVALID_STOP_ID, "19000077")
    }

    @ParameterizedTest
    @CsvSource(value = ["NULL", "9000", "900022", "9000A"], nullValues = ["NULL"])
    fun `ARS가 없거나 형식이 틀리면 로그에 정류장 ID를 남긴다`(arsNo: String?) {
        val invalid = snapshot.copy(stops = listOf(stopA, stopB.copy(arsNo = arsNo)))

        assertStopLogged(invalid, CampaignResult.KIT_INVALID_ARS, "190000002")
    }

    @Test
    fun `묶음 안에서 ARS가 겹치면 로그에 겹친 정류장 ID를 모두 남긴다`() {
        val duplicated = snapshot.copy(stops = listOf(stopA, stopB.copy(arsNo = stopA.arsNo)))

        assertStopLogged(duplicated, CampaignResult.KIT_ARS_SHARED, "190000001", "190000002")
    }

    @Test
    fun `묶음 밖 정류장과 ARS가 겹치면 로그에 정류장 ID를 남긴다`() {
        val shared = snapshot.copy(stops = listOf(stopA, stopB.copy(arsSharedWithOtherStop = true)))

        assertStopLogged(shared, CampaignResult.KIT_ARS_SHARED, "190000002")
    }

    @Test
    fun `정류장 좌표가 범위를 벗어나면 로그에 정류장 ID를 남긴다`() {
        val outside = snapshot.copy(stops = listOf(stopA, stopB.copy(yCrd = BigDecimal("32.9999999"))))

        assertStopLogged(outside, CampaignResult.KIT_INVALID_COORDINATE, "190000002")
    }

    @Test
    fun `생활인구 정류장이 묶음에 없으면 로그에 정류장 ID를 남긴다`() {
        val missing = snapshot.copy(lifepopStopIds = listOf("190000001", "199999999"))

        assertStopLogged(missing, CampaignResult.KIT_LIFEPOP_STOP_NOT_IN_BUNDLE, "199999999")
    }

    @Test
    fun `고객 이름에 쓸 수 없는 문자가 있으면 로그에 customer 칸만 남긴다`() {
        assertUnsafeFieldLogged(snapshot.copy(customer = "가상의원<b>"), "customer")
    }

    @Test
    fun `주소에 쓸 수 없는 문자가 있으면 로그에 address 칸만 남긴다`() {
        assertUnsafeFieldLogged(snapshot.copy(address = "서울특별시 가상구 예시로 1<b>"), "address")
    }

    @Test
    fun `비고에 쓸 수 없는 문자가 있으면 로그에 customerNote 칸만 남긴다`() {
        assertUnsafeFieldLogged(snapshot.copy(customerNote = "예시 비고\""), "customerNote")
    }

    @Test
    fun `정류장 이름에 쓸 수 없는 문자가 있으면 로그에 stopName 칸과 정류장 ID를 남긴다`() {
        val unsafe = snapshot.copy(stops = listOf(stopA, stopB.copy(name = "가상 정류장 B>")))

        assertUnsafeFieldLogged(unsafe, "stopName")
        assertStopLogged(unsafe, CampaignResult.KIT_UNSAFE_TEXT, "190000002")
    }

    @ParameterizedTest
    @CsvSource("-417, 523", "417, -523")
    fun `개월 수가 올바르지 않으면 로그에 청구와 보너스 개월 수를 남긴다`(billableMonths: Int, bonusMonths: Int) {
        assertMonthsLogged(snapshot.copy(billableMonths = billableMonths, bonusMonths = bonusMonths))
    }

    @Test
    fun `노출 기간이 비었으면 로그에 청구와 보너스 개월 수를 남긴다`() {
        assertMonthsLogged(snapshot.copy(exposureEndAt = snapshot.exposureStartAt, billableMonths = 417, bonusMonths = 523))
    }

    @Test
    fun `금액이 음수면 G0008로 거절하고 WARN 로그를 남긴다`() {
        val negative = snapshot.copy(paidSaleTotal = BigDecimal("-1"))

        val rejection = reject(negative)

        assertThat(rejection.result).isEqualTo(CampaignResult.KIT_INVALID_AMOUNT)
        assertThat(rejection.warnings).isNotBlank()
        assertNoPersonalData(rejection, negative)
    }

    @Test
    fun `정류장이 없거나 주소가 비었거나 무상 묶음에 금액이 있어 거절해도 개인정보를 로그에 남기지 않는다`() {
        val withoutStops = snapshot.copy(stops = emptyList())
        val withoutAddress = snapshot.copy(address = " ")
        val freeWithFee = allFree.copy(paidSaleTotal = BigDecimal("1728390"))

        listOf(withoutStops, withoutAddress, freeWithFee).forEach { assertNoPersonalData(reject(it), it) }
    }

    private fun contractJson(source: ReportBundleSnapshot): JsonNode =
        mapper.readTree(mapper.writeValueAsString(KitConfigMapper.toKitConfig(source))).get("contract")

    private fun reject(source: ReportBundleSnapshot): Rejection {
        lateinit var result: Result
        val logs = LogCapture.of(KitConfigMapper::class, Level.TRACE) {
            result = assertThrows<BusinessException> { KitConfigMapper.toKitConfig(source) }.result
        }

        return Rejection(
            result = result,
            warnings = logs.filter { it.level == Level.WARN }.joinToString("\n") { it.message },
            allLogs = logs.joinToString("\n") { it.message },
        )
    }

    private fun assertNoFeeKeys(contract: JsonNode) {
        assertThat(contract.has("monthly_fee")).isFalse()
        assertThat(contract.has("total")).isFalse()
    }

    private fun assertStopLogged(
        source: ReportBundleSnapshot,
        expected: CampaignResult,
        vararg stopIds: String,
    ) {
        val rejection = reject(source)

        assertThat(rejection.result).isEqualTo(expected)
        assertThat(rejection.warnings).contains(*stopIds)
        assertNoPersonalData(rejection, source)
    }

    private fun assertUnsafeFieldLogged(source: ReportBundleSnapshot, field: String) {
        val rejection = reject(source)

        assertThat(rejection.result).isEqualTo(CampaignResult.KIT_UNSAFE_TEXT)
        assertThat(TEXT_FIELDS.filter { Regex("\\b$it\\b").containsMatchIn(rejection.warnings) }).containsExactly(field)
        assertNoPersonalData(rejection, source)
    }

    private fun assertMonthsLogged(source: ReportBundleSnapshot) {
        val rejection = reject(source)

        assertThat(rejection.result).isEqualTo(CampaignResult.KIT_INVALID_PERIOD)
        assertThat(rejection.warnings).contains(source.billableMonths.toString(), source.bonusMonths.toString())
        assertNoPersonalData(rejection, source)
    }

    private fun assertNoPersonalData(rejection: Rejection, source: ReportBundleSnapshot) {
        val values = personalValues(snapshot) + personalValues(source)

        assertThat(values.filter { it in rejection.allLogs }).isEmpty()
    }

    private fun personalValues(source: ReportBundleSnapshot): List<String> {
        val texts = listOf(source.customer, source.address, source.customerNote.orEmpty()) + source.stops.map { it.name }
        val coordinates = listOf(source.hospitalLatitude, source.hospitalLongitude).map { it.toPlainString() }

        return (texts + coordinates).map { it.trim() }.filter { it.isNotEmpty() }
    }

    private data class Rejection(
        val result: Result,
        val warnings: String,
        val allLogs: String,
    )

    private companion object {

        val TEXT_FIELDS = listOf("customer", "address", "customerNote", "stopName")
    }
}
