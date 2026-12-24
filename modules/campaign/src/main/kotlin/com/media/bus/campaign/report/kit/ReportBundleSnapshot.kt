package com.media.bus.campaign.report.kit

import java.math.BigDecimal
import java.time.OffsetDateTime

/** 송출리포트 키트 설정을 만들 계약 묶음 스냅샷. `bonusMonths`는 기간 보너스와 협의로 준 무상 개월(정책 Q22)을 합친 청구 없는 노출 개월이다 */
data class ReportBundleSnapshot(
    val customer: String,
    val address: String,
    val hospitalLatitude: BigDecimal,
    val hospitalLongitude: BigDecimal,
    val exposureStartAt: OffsetDateTime,
    val exposureEndAt: OffsetDateTime,
    val billableMonths: Int,
    val bonusMonths: Int,
    val paidSaleTotal: BigDecimal?,
    val customerNote: String?,
    val stops: List<ReportStopSnapshot>,
    val lifepopStopIds: List<String>?,
)

/** 묶음 안 정류장 하나. 좌표와 ARS는 DB 칸 그대로(`x_crd`=경도, `y_crd`=위도, ARS가 없으면 null)이고 거절은 변환기가 한다 */
data class ReportStopSnapshot(
    val stopId: String,
    val arsNo: String?,
    val name: String,
    val xCrd: BigDecimal,
    val yCrd: BigDecimal,
    val free: Boolean,
    val arsSharedWithOtherStop: Boolean,
)
