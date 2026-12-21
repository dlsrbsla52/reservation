package com.media.bus.iam.sales.zone.service

import com.media.bus.iam.sales.zone.entity.enums.ZoneJudgement
import com.media.bus.iam.sales.zone.entity.enums.ZoneType
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import java.util.*

/** 표의 배정은 `지역코드=주인`이고, 주인은 OURS(우리 파트너 구역)·OTHER(다른 파트너 구역)·STAFF·COMMON이다 */
@DisplayName("판매 구역 판정")
class SalesZoneEligibilitySpecTest {

    private val agencyId = UUID.randomUUID()

    @ParameterizedTest(name = "[{0}] 정류장, [{1}] 배정이면 {2}")
    @CsvSource(
        delimiter = '|',
        value = [
            "41130 41 | 41130=OURS          | ALLOWED",
            "41130 41 | 41130=COMMON        | ALLOWED",
            "41130 41 | 41130=OTHER         | OTHER_ZONE",
            "41130 41 | 41130=STAFF         | OTHER_ZONE",
            "41130 41 |                     | NO_ZONE",
            "41130 41 | 41110=OURS          | NO_ZONE",
            "41130 41 | 11=COMMON           | NO_ZONE",
            "41130 41 | 41110=OTHER 11=STAFF | NO_ZONE",
        ],
    )
    fun `우리 구역과 공통 구역은 허용이고 다른 파트너와 직원 구역은 다른 구역이고 어디에도 없으면 구역 없음이다`(
        chain: String,
        districts: String?,
        expected: ZoneJudgement,
    ) {
        assertThat(judge(chain, districts)).isEqualTo(expected)
    }

    @ParameterizedTest(name = "[{0}] 정류장, [{1}] 배정이면 {2}")
    @CsvSource(
        delimiter = '|',
        value = [
            "41111 41110 41 | 41110=OURS   | ALLOWED",
            "41111 41110 41 | 41110=COMMON | ALLOWED",
            "41111 41110 41 | 41110=OTHER  | OTHER_ZONE",
            "41111 41110 41 | 41110=STAFF  | OTHER_ZONE",
            "41113 41110 41 | 41110=OURS   | ALLOWED",
            "41111 41110 41 | 41=OURS      | ALLOWED",
            "41111 41110 41 | 41=COMMON    | ALLOWED",
            "41111 41110 41 | 41=OTHER     | OTHER_ZONE",
            "41111 41110 41 | 41=STAFF     | OTHER_ZONE",
            "41110 41       | 41=OURS      | ALLOWED",
            "41130 41       | 41=OTHER     | OTHER_ZONE",
            "11110 11       | 41=OURS      | NO_ZONE",
        ],
    )
    fun `시나 시도로 지정하면 그 안의 구와 시의 정류장도 포함된다`(
        chain: String,
        districts: String?,
        expected: ZoneJudgement,
    ) {
        assertThat(judge(chain, districts)).isEqualTo(expected)
    }

    @ParameterizedTest(name = "[{0}] 정류장, [{1}] 배정이면 {2}")
    @CsvSource(
        delimiter = '|',
        value = [
            "41111 41110 41 | 41111=OURS             | ALLOWED",
            "41111 41110 41 | 41111=OTHER            | OTHER_ZONE",
            "41113 41110 41 | 41111=OURS             | NO_ZONE",
            "41113 41110 41 | 41111=OTHER            | NO_ZONE",
            "41110 41       | 41111=OURS             | NO_ZONE",
            "41             | 41110=OURS             | NO_ZONE",
            "41111 41110 41 | 41111=OTHER 41113=OURS | OTHER_ZONE",
            "41113 41110 41 | 41111=OTHER 41113=OURS | ALLOWED",
        ],
    )
    fun `구로 지정하면 그 구의 정류장만 포함된다`(
        chain: String,
        districts: String?,
        expected: ZoneJudgement,
    ) {
        assertThat(judge(chain, districts)).isEqualTo(expected)
    }

    @ParameterizedTest(name = "[{0}] 배정")
    @CsvSource(delimiter = '|', value = ["''", "41=OURS", "41=OTHER", "41=COMMON 11=STAFF"])
    fun `정류장의 지역이 없으면 배정과 상관없이 지역 확인 전이다`(districts: String) {
        val assigned = districtsOf(districts)

        assertThat(SalesZoneEligibility.judge(null, assigned, agencyId)).isEqualTo(ZoneJudgement.UNKNOWN_REGION)
        assertThat(SalesZoneEligibility.judge(emptyList(), assigned, agencyId)).isEqualTo(ZoneJudgement.UNKNOWN_REGION)
    }

    @Test
    fun `같은 배정이라도 묻는 회사에 따라 판정이 다르다`() {
        val otherAgencyId = UUID.randomUUID()
        val districts = listOf(ZoneDistrictOnDate("41130", ZoneType.PARTNER, otherAgencyId))
        val chain = listOf("41130", "41")

        assertThat(SalesZoneEligibility.judge(chain, districts, otherAgencyId)).isEqualTo(ZoneJudgement.ALLOWED)
        assertThat(SalesZoneEligibility.judge(chain, districts, agencyId)).isEqualTo(ZoneJudgement.OTHER_ZONE)
    }

    private fun judge(chain: String, districts: String?): ZoneJudgement =
        SalesZoneEligibility.judge(chain.split(" "), districtsOf(districts), agencyId)

    private fun districtsOf(text: String?): List<ZoneDistrictOnDate> = text.orEmpty().split(" ").filter { it.isNotBlank() }.map {
        val (code, owner) = it.split("=")

        when (owner) {
            "OURS" -> ZoneDistrictOnDate(code, ZoneType.PARTNER, agencyId)
            "OTHER" -> ZoneDistrictOnDate(code, ZoneType.PARTNER, UUID.randomUUID())
            else -> ZoneDistrictOnDate(code, ZoneType.valueOf(owner), null)
        }
    }
}
