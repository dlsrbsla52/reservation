package com.media.bus.campaign.report.kit

import com.media.bus.campaign.result.CampaignResult
import com.media.bus.common.exceptions.BusinessException
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper
import java.math.BigDecimal
import java.time.OffsetDateTime

/** 계약 묶음 스냅샷 → 송출리포트 키트 설정 변환 규칙 */
class KitConfigMapperTest {

    private val mapper = JsonMapper.builder().build()

    private fun stop(
        stopId: String,
        ars: String,
        name: String,
        lng: String,
        lat: String,
        free: Boolean = false,
        arsShared: Boolean = false,
    ) = ReportStopSnapshot(
        stopId = stopId,
        arsNo = ars,
        name = name,
        xCrd = BigDecimal(lng),
        yCrd = BigDecimal(lat),
        free = free,
        arsSharedWithOtherStop = arsShared,
    )

    private val stopA = stop("190000001", "90001", "가상 정류장 A", lng = "127.0012345", lat = "37.5012345")
    private val stopB = stop("190000002", "90002", "가상 정류장 B", lng = "127.0023456", lat = "37.5023456")
    private val stopC = stop("190000003", "90003", "가상 정류장 C", lng = "127.0034567", lat = "37.5034567", free = true)

    private val snapshot = ReportBundleSnapshot(
        customer = "가상의원",
        address = "서울특별시 가상구 예시로 1",
        hospitalLatitude = BigDecimal("37.5000000"),
        hospitalLongitude = BigDecimal("127.0000000"),
        exposureStartAt = OffsetDateTime.parse("2026-12-31T15:00:00Z"),
        exposureEndAt = OffsetDateTime.parse("2028-03-01T00:00:00+09:00"),
        billableMonths = 11,
        bonusMonths = 3,
        paidSaleTotal = BigDecimal("1728390"),
        customerNote = " 예시 비고 ",
        stops = listOf(stopA, stopB, stopC),
        lifepopStopIds = listOf("190000001"),
    )

    private fun json(snapshot: ReportBundleSnapshot): JsonNode =
        mapper.readTree(mapper.writeValueAsString(KitConfigMapper.toKitConfig(snapshot)))

    private fun rejected(snapshot: ReportBundleSnapshot) =
        assertThrows<BusinessException> { KitConfigMapper.toKitConfig(snapshot) }.result

    @Test
    fun `합성 스냅샷을 키트 설정 예시와 키 이름·구조·값이 같은 JSON으로 바꾼다`() {
        val expected = mapper.readTree(checkNotNull(javaClass.getResource("/kit/synthetic-config.json")).readText())

        val actual = json(snapshot)

        assertThat(actual).isEqualTo(expected)
    }

    @Test
    fun `월 광고비가 없으면 monthly_fee와 total 키를 넣지 않는다`() {
        val contract = json(snapshot.copy(paidSaleTotal = null)).get("contract")

        assertThat(contract.propertyNames()).containsExactly("start", "end", "months", "bonus_months", "note")
    }

    @Test
    fun `월 광고비는 유료 금액 합을 보너스 포함 노출 개월로 나눠 원 미만을 버린다`() {
        val contract = json(snapshot.copy(paidSaleTotal = BigDecimal("777777.90"), billableMonths = 5, bonusMonths = 3)).get("contract")

        assertThat(contract.get("monthly_fee").asLong()).isEqualTo(97222)
        assertThat(contract.get("total").asLong()).isEqualTo(777777)
    }

    @Test
    fun `contract와 정류장에는 허용한 칸만 들어간다`() {
        val root = json(snapshot)

        assertThat(root.propertyNames()).isSubsetOf("customer", "address", "hospital_latlng", "stops", "contract", "lifepop_stops")
        assertThat(root.get("contract").propertyNames()).isSubsetOf("start", "end", "months", "bonus_months", "monthly_fee", "total", "note")
        root.get("stops").forEach { assertThat(it.propertyNames()).isSubsetOf("ars", "name", "latlng", "service", "stop_id") }
    }

    @Test
    fun `비고가 비어 있으면 note 키를 넣지 않는다`() {
        val contract = json(snapshot.copy(customerNote = "  ")).get("contract")

        assertThat(contract.has("note")).isFalse()
    }

    @Test
    fun `묶음 안에서 같은 ARS를 쓰는 정류장이 있으면 거절한다`() {
        val sameArs = stopB.copy(arsNo = stopA.arsNo)

        assertThat(rejected(snapshot.copy(stops = listOf(stopA, sameArs)))).isEqualTo(CampaignResult.KIT_ARS_SHARED)
    }

    @Test
    fun `묶음 밖의 다른 정류장이 같은 ARS를 쓰면 거절한다`() {
        val shared = stopA.copy(arsSharedWithOtherStop = true)

        assertThat(rejected(snapshot.copy(stops = listOf(shared, stopB), lifepopStopIds = null))).isEqualTo(CampaignResult.KIT_ARS_SHARED)
    }

    @Test
    fun `좌표는 위도 경도 순서로 넣는다`() {
        val root = json(snapshot)

        val latlng = root.get("stops").get(0).get("latlng")
        assertThat(latlng.get(0).asDouble()).isEqualTo(37.5012345)
        assertThat(latlng.get(1).asDouble()).isEqualTo(127.0012345)
        assertThat(root.get("hospital_latlng").get(0).asDouble()).isEqualTo(37.5)
    }

    @Test
    fun `위도와 경도가 뒤바뀐 좌표는 거절한다`() {
        val swapped = stopA.copy(xCrd = stopA.yCrd, yCrd = stopA.xCrd)

        assertThat(rejected(snapshot.copy(stops = listOf(swapped, stopB)))).isEqualTo(CampaignResult.KIT_INVALID_COORDINATE)
        assertThat(rejected(snapshot.copy(hospitalLatitude = BigDecimal.ZERO))).isEqualTo(CampaignResult.KIT_INVALID_HOSPITAL_COORDINATE)
    }

    @Test
    fun `무상 정류장만 service true를 넣고 유상 정류장에는 키를 넣지 않는다`() {
        val stops = json(snapshot).get("stops")

        assertThat(stops.get(0).has("service")).isFalse()
        assertThat(stops.get(1).has("service")).isFalse()
        assertThat(stops.get(2).get("service").asBoolean()).isTrue()
    }

    @Test
    fun `날짜는 서울 기준 yyyyMMdd이고 끝 날짜는 노출 마지막 날이다`() {
        val contract = json(
            snapshot.copy(
                exposureStartAt = OffsetDateTime.parse("2027-03-24T15:00:00Z"),
                exposureEndAt = OffsetDateTime.parse("2027-09-24T15:00:00Z"),
                billableMonths = 6,
                bonusMonths = 0,
            ),
        ).get("contract")

        assertThat(contract.get("start").asString()).isEqualTo("20270325")
        assertThat(contract.get("end").asString()).isEqualTo("20270924")
        assertThat(contract.get("months").asInt()).isEqualTo(6)
        assertThat(contract.get("bonus_months").asInt()).isEqualTo(0)
    }

    @Test
    fun `노출 기간이 비었거나 청구 개월이 없으면 거절한다`() {
        assertThat(rejected(snapshot.copy(exposureEndAt = snapshot.exposureStartAt))).isEqualTo(CampaignResult.KIT_INVALID_PERIOD)
        assertThat(rejected(snapshot.copy(billableMonths = 0))).isEqualTo(CampaignResult.KIT_INVALID_PERIOD)
        assertThat(rejected(snapshot.copy(bonusMonths = -1))).isEqualTo(CampaignResult.KIT_INVALID_PERIOD)
    }

    @Test
    fun `9자리가 아닌 정류소 ID와 5자리가 아닌 ARS는 거절한다`() {
        assertThat(rejected(snapshot.copy(stops = listOf(stopA.copy(stopId = "90001"))))).isEqualTo(CampaignResult.KIT_INVALID_STOP_ID)
        assertThat(rejected(snapshot.copy(stops = listOf(stopA.copy(arsNo = "9000"))))).isEqualTo(CampaignResult.KIT_INVALID_ARS)
    }

    @Test
    fun `생활인구 정류장은 ARS로 바꾸고 묶음에 없는 정류장은 거절한다`() {
        val lifepop = json(snapshot.copy(lifepopStopIds = listOf("190000002", "190000003", "190000002"))).get("lifepop_stops")

        assertThat((0 until lifepop.size()).map { lifepop.get(it).asString() }).containsExactly("90002", "90003")
        assertThat(json(snapshot.copy(lifepopStopIds = emptyList())).has("lifepop_stops")).isFalse()
        assertThat(rejected(snapshot.copy(lifepopStopIds = listOf("199999999")))).isEqualTo(CampaignResult.KIT_LIFEPOP_STOP_NOT_IN_BUNDLE)
    }

    @Test
    fun `HTML 태그나 속성을 깰 문자가 든 고객 이름·주소·비고·정류장 이름은 거절한다`() {
        assertThat(rejected(snapshot.copy(customer = "가상의원</script>"))).isEqualTo(CampaignResult.KIT_UNSAFE_TEXT)
        assertThat(rejected(snapshot.copy(address = "가상로 <b>1</b>"))).isEqualTo(CampaignResult.KIT_UNSAFE_TEXT)
        assertThat(rejected(snapshot.copy(customerNote = "<img src=x onerror=alert(1)>"))).isEqualTo(CampaignResult.KIT_UNSAFE_TEXT)
        val quoted = stopA.copy(name = "가상\" onfocus=\"alert(1)")
        assertThat(rejected(snapshot.copy(stops = listOf(quoted, stopB, stopC)))).isEqualTo(CampaignResult.KIT_UNSAFE_TEXT)
    }

    @Test
    fun `작은따옴표·앰퍼샌드·괄호처럼 HTML을 깨지 않는 문자는 받는다`() {
        val name = json(snapshot.copy(stops = listOf(stopA.copy(name = "가상(입구) & '앞'"), stopB, stopC))).get("stops").get(0).get("name")

        assertThat(name.asString()).isEqualTo("가상(입구) & '앞'")
    }

    @Test
    fun `정류장이 없거나 고객 정보가 비었거나 광고비가 음수면 거절한다`() {
        assertThat(rejected(snapshot.copy(stops = emptyList()))).isEqualTo(CampaignResult.KIT_NO_STOPS)
        assertThat(rejected(snapshot.copy(address = " "))).isEqualTo(CampaignResult.KIT_CUSTOMER_REQUIRED)
        assertThat(rejected(snapshot.copy(paidSaleTotal = BigDecimal("-1")))).isEqualTo(CampaignResult.KIT_INVALID_AMOUNT)
    }
}
