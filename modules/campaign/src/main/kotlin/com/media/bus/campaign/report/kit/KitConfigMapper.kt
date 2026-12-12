package com.media.bus.campaign.report.kit

import com.media.bus.campaign.result.CampaignResult
import com.media.bus.common.exceptions.BusinessException
import org.slf4j.LoggerFactory
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** 계약 묶음 스냅샷을 송출리포트 키트 설정으로 바꾼다 */
object KitConfigMapper {

    private val log = LoggerFactory.getLogger(KitConfigMapper::class.java)

    private val SEOUL: ZoneId = ZoneId.of("Asia/Seoul")
    private val DATE_FORMAT: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyyMMdd", Locale.ROOT)
    private val STOP_ID_FORMAT = Regex("^\\d{9}$")
    private val ARS_FORMAT = Regex("^\\d{5}$")
    private val LATITUDE_RANGE = BigDecimal("33")..BigDecimal("39")
    private val LONGITUDE_RANGE = BigDecimal("124")..BigDecimal("132")
    private val UNSAFE_HTML_CHARS = charArrayOf('<', '>', '"')

    /** 키트 규칙(ARS 중복 거절, 좌표 순서, 무상 표시, 금액이 없으면 키 생략)에 맞춰 설정을 만든다. */
    fun toKitConfig(snapshot: ReportBundleSnapshot): KitConfig {
        val customer = snapshot.customer.trim()
        val address = snapshot.address.trim()
        if (customer.isEmpty() || address.isEmpty()) throw BusinessException(CampaignResult.KIT_CUSTOMER_REQUIRED)
        if (snapshot.stops.isEmpty()) throw BusinessException(CampaignResult.KIT_NO_STOPS)
        rejectUnsafeText(listOf(customer, address, snapshot.customerNote.orEmpty()) + snapshot.stops.map { it.name })
        snapshot.stops.forEach(::validateStop)
        rejectSharedArs(snapshot.stops)

        return KitConfig(
            customer = customer,
            address = address,
            hospitalLatlng = latlng(snapshot.hospitalLatitude, snapshot.hospitalLongitude),
            stops = snapshot.stops.map(::toKitStop),
            contract = toKitContract(snapshot),
            lifepopStops = lifepopArs(snapshot),
        )
    }

    /** 키트가 이 값들을 이스케이프 없이 HTML(`innerHTML`, 큰따옴표 속성, `<script>` 안 JSON)에 넣으므로 태그·속성을 깰 문자를 거절한다 */
    private fun rejectUnsafeText(texts: List<String>) {
        if (texts.none { text -> text.indexOfAny(UNSAFE_HTML_CHARS) >= 0 }) return
        log.warn("[KitConfigMapper] HTML에 그대로 넣을 수 없는 문자가 든 값이 있음")
        throw BusinessException(CampaignResult.KIT_UNSAFE_TEXT)
    }

    private fun validateStop(stop: ReportStopSnapshot) {
        if (!STOP_ID_FORMAT.matches(stop.stopId)) {
            log.warn("[KitConfigMapper] 표준 정류소 ID 형식 아님: stopId={}, ars={}", stop.stopId, stop.arsNo)
            throw BusinessException(CampaignResult.KIT_INVALID_STOP_ID)
        }

        if (!ARS_FORMAT.matches(stop.arsNo)) {
            log.warn("[KitConfigMapper] ARS 형식 아님: stopId={}, ars={}", stop.stopId, stop.arsNo)
            throw BusinessException(CampaignResult.KIT_INVALID_ARS)
        }
    }

    private fun rejectSharedArs(stops: List<ReportStopSnapshot>) {
        val duplicated = stops.groupBy { it.arsNo }.filterValues { it.size > 1 }.keys
        val sharedOutside = stops.filter { it.arsSharedWithOtherStop }.map { it.arsNo }.toSet()
        if (duplicated.isEmpty() && sharedOutside.isEmpty()) return
        log.warn("[KitConfigMapper] ARS를 같이 쓰는 정류장: 묶음 안={}, 묶음 밖={}", duplicated, sharedOutside)
        throw BusinessException(CampaignResult.KIT_ARS_SHARED)
    }

    private fun toKitStop(stop: ReportStopSnapshot) = KitStop(
        ars = stop.arsNo,
        name = stop.name.trim(),
        latlng = latlng(latitude = stop.yCrd, longitude = stop.xCrd),
        service = if (stop.free) true else null,
        stopId = stop.stopId,
    )

    private fun toKitContract(snapshot: ReportBundleSnapshot): KitContract {
        if (snapshot.billableMonths < 1 || snapshot.bonusMonths < 0 || !snapshot.exposureEndAt.isAfter(snapshot.exposureStartAt)) {
            throw BusinessException(CampaignResult.KIT_INVALID_PERIOD)
        }

        val fee = feeOf(snapshot.paidSaleTotal, snapshot.billableMonths + snapshot.bonusMonths)

        return KitContract(
            start = seoulDate(snapshot.exposureStartAt),
            end = seoulDate(snapshot.exposureEndAt.minusNanos(1)),
            months = snapshot.billableMonths,
            bonusMonths = snapshot.bonusMonths,
            monthlyFee = fee?.monthly,
            total = fee?.total,
            note = snapshot.customerNote?.trim()?.ifEmpty { null },
        )
    }

    /** 월 광고비 = 유료 정류장 할인 후 금액 합 ÷ 보너스 포함 노출 개월 수(원 미만 버림). 금액이 없으면 null */
    private fun feeOf(paidSaleTotal: BigDecimal?, exposureMonths: Int): Fee? {
        if (paidSaleTotal == null) return null
        if (paidSaleTotal.signum() < 0) throw BusinessException(CampaignResult.KIT_INVALID_AMOUNT)
        val monthly = paidSaleTotal.divide(BigDecimal(exposureMonths), 0, RoundingMode.DOWN).toLong()
        if (monthly <= 0) return null

        return Fee(monthly = monthly, total = paidSaleTotal.setScale(0, RoundingMode.DOWN).toLong())
    }

    private fun lifepopArs(snapshot: ReportBundleSnapshot): List<String>? {
        val ids = snapshot.lifepopStopIds?.takeIf { it.isNotEmpty() } ?: return null
        val arsById = snapshot.stops.associate { it.stopId to it.arsNo }

        return ids.distinct().map { id ->
            arsById[id] ?: run {
                log.warn("[KitConfigMapper] 생활인구 대상 정류장이 묶음에 없음: stopId={}", id)
                throw BusinessException(CampaignResult.KIT_LIFEPOP_STOP_NOT_IN_BUNDLE)
            }
        }
    }

    /** 키트 좌표는 [위도, 경도] 순서다 */
    private fun latlng(latitude: BigDecimal, longitude: BigDecimal): List<Double> {
        if (latitude !in LATITUDE_RANGE || longitude !in LONGITUDE_RANGE) {
            log.warn("[KitConfigMapper] 국내 범위 밖 좌표: lat={}, lng={}", latitude, longitude)
            throw BusinessException(CampaignResult.KIT_INVALID_COORDINATE)
        }

        return listOf(latitude.toDouble(), longitude.toDouble())
    }

    private fun seoulDate(at: OffsetDateTime): String = at.atZoneSameInstant(SEOUL).format(DATE_FORMAT)

    private data class Fee(
        val monthly: Long,
        val total: Long,
    )
}
