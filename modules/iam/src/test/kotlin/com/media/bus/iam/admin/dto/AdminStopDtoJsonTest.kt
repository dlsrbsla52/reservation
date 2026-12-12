package com.media.bus.iam.admin.dto

import com.media.bus.iam.port.dto.stop.StopInfo
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import tools.jackson.databind.json.JsonMapper
import java.math.BigDecimal
import java.time.OffsetDateTime
import java.util.*

/** 관리자 정류소 API의 프런트 JSON 계약 */
class AdminStopDtoJsonTest {

    private val mapper = JsonMapper.builder().build()

    @Test
    fun `관리자 정류소 응답 StopResponse 는 xCrd·yCrd 로 직렬화된다`() {
        val info = stopInfo(arsNo = "11833")

        val fields = mapper.readTree(mapper.writeValueAsString(StopResponse.of(info))).propertyNames().toSet()

        assertThat(fields).contains("xCrd", "yCrd")
        assertThat(fields).doesNotContain("xcrd", "ycrd")
    }

    @Test
    fun `관리자 정류소 응답은 9자리 stopId 와 arsNo 를 내보내고 nodeId 칸은 없다`() {
        val node = mapper.readTree(mapper.writeValueAsString(StopResponse.of(stopInfo(arsNo = "11833"))))

        assertThat(node.get("stopId").asString()).isEqualTo("110000669")
        assertThat(node.get("arsNo").asString()).isEqualTo("11833")
        assertThat(node.has("nodeId")).isFalse()
    }

    @Test
    fun `정류장 번호가 없는 정류소는 arsNo 가 null 이다`() {
        val response = StopResponse.of(stopInfo(arsNo = null))

        assertThat(response.arsNo).isNull()
    }

    @Test
    fun `프런트가 보낸 xCrd·yCrd 를 정류소 등록 요청으로 역직렬화하고 포트 입력으로 옮긴다`() {
        val body =
            """{"stopId":"110000669","stopName":"강남역","xCrd":"127.0627647","yCrd":"37.6472686","arsNo":"11833","stopsType":"ROADSIDE_TIMED"}"""

        val request = mapper.readValue(body, CreateSimpleStopRequest::class.java)

        assertThat(request.xCrd).isEqualTo("127.0627647")
        assertThat(request.toPortRequest().yCrd).isEqualTo("37.6472686")
        assertThat(request.toPortRequest().stopId).isEqualTo("110000669")
        assertThat(request.toPortRequest().arsNo).isEqualTo("11833")
    }

    @Test
    fun `정류소 등록 요청의 arsNo 는 정리하지 않고 받은 그대로 포트로 옮긴다`() {
        val omitted = """{"stopId":"110000669","stopName":"강남역","xCrd":"127.0","yCrd":"37.5","stopsType":"ROADSIDE_TIMED"}"""
        val blank = """{"stopId":"110000669","stopName":"강남역","xCrd":"127.0","yCrd":"37.5","arsNo":" ","stopsType":"ROADSIDE_TIMED"}"""
        val padded = """{"stopId":"110000669","stopName":"강남역","xCrd":"127.0","yCrd":"37.5","arsNo":" 11833 ","stopsType":"ROADSIDE_TIMED"}"""

        assertThat(mapper.readValue(omitted, CreateSimpleStopRequest::class.java).toPortRequest().arsNo).isNull()
        assertThat(mapper.readValue(blank, CreateSimpleStopRequest::class.java).toPortRequest().arsNo).isEqualTo(" ")
        assertThat(mapper.readValue(padded, CreateSimpleStopRequest::class.java).toPortRequest().arsNo).isEqualTo(" 11833 ")
    }

    private fun stopInfo(arsNo: String?): StopInfo {
        val now = OffsetDateTime.parse("2026-03-15T08:03:28Z")

        return StopInfo(
            id = UUID.randomUUID(),
            stopId = "110000669",
            stopName = "중계역",
            xCrd = "127.0627647",
            yCrd = "37.6472686",
            arsNo = arsNo,
            stopsType = "ROADSIDE_TIMED",
            createdAt = now,
            updatedAt = now,
            unitPrice = BigDecimal("1500.00"),
        )
    }
}
