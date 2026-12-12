package com.media.bus.campaign.report.kit

import com.fasterxml.jackson.annotation.JsonInclude
import com.fasterxml.jackson.annotation.JsonProperty
import com.fasterxml.jackson.annotation.JsonPropertyOrder

/** 송출리포트 키트 `설정/<고객>.json`과 칸 이름·형식이 같은 설정 */
@JsonInclude(JsonInclude.Include.NON_NULL)
@JsonPropertyOrder("customer", "address", "hospital_latlng", "stops", "contract", "lifepop_stops")
data class KitConfig(
    @get:JsonProperty("customer") val customer: String,
    @get:JsonProperty("address") val address: String,
    @get:JsonProperty("hospital_latlng") val hospitalLatlng: List<Double>,
    @get:JsonProperty("stops") val stops: List<KitStop>,
    @get:JsonProperty("contract") val contract: KitContract,
    @get:JsonProperty("lifepop_stops") val lifepopStops: List<String>?,
)

/** 키트 정류장. `stop_id`는 지금 키트가 읽지 않는 9자리 표준 정류소 ID */
@JsonInclude(JsonInclude.Include.NON_NULL)
@JsonPropertyOrder("ars", "name", "latlng", "service", "stop_id")
data class KitStop(
    @get:JsonProperty("ars") val ars: String,
    @get:JsonProperty("name") val name: String,
    @get:JsonProperty("latlng") val latlng: List<Double>,
    @get:JsonProperty("service") val service: Boolean?,
    @get:JsonProperty("stop_id") val stopId: String,
)

/** 키트 계약 칸. 키트가 이 객체를 리포트 HTML에 통째로 넣으므로 고객에게 보여도 되는 칸만 둔다 */
@JsonInclude(JsonInclude.Include.NON_NULL)
@JsonPropertyOrder("start", "end", "months", "bonus_months", "monthly_fee", "total", "note")
data class KitContract(
    @get:JsonProperty("start") val start: String,
    @get:JsonProperty("end") val end: String,
    @get:JsonProperty("months") val months: Int,
    @get:JsonProperty("bonus_months") val bonusMonths: Int,
    @get:JsonProperty("monthly_fee") val monthlyFee: Long?,
    @get:JsonProperty("total") val total: Long?,
    @get:JsonProperty("note") val note: String?,
)
