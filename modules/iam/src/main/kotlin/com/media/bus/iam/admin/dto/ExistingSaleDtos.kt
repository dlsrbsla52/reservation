package com.media.bus.iam.admin.dto

import com.media.bus.common.entity.common.BaseEnum
import jakarta.validation.constraints.Size

/** 판매 목록의 한 줄. 파일 값 그대로라 비어 있을 수 있다 */
data class ExistingSaleRow(
    val arsNo: String?,
    val stopName: String?,
    val endDate: String?,
    val confirmed: Boolean?,
)

/** 기존 판매분 미리보기·넣기 요청 */
data class ExistingSaleRequest(
    @field:Size(min = 1, max = 1000, message = "한 번에 1줄 이상 1,000줄 이하로 보내주세요.")
    val rows: List<ExistingSaleRow>,
)

/** 판매 목록 한 줄의 처리 결과 */
enum class ExistingSaleRowOutcome(
    override val displayName: String,
) : BaseEnum {
    READY("넣을 수 있음"),
    CREATED("넣음"),
    NAME_DIFFERENT("이름이 다름"),
    NOT_FOUND("등급표에 없는 코드"),
    AMBIGUOUS("정류장을 하나로 정할 수 없음"),
    NOT_REGISTERED("아직 등록되지 않은 정류장"),
    ALREADY_SOLD("겹치는 계약이 있음"),
    ENDED("종료일이 지남"),
    INVALID("날짜나 코드 형식이 다름"),
    DUPLICATED("파일 안에서 겹침"),
    FAILED("넣지 못함"),
    ;

    companion object {

        fun fromName(name: String): ExistingSaleRowOutcome? = BaseEnum.fromName<ExistingSaleRowOutcome>(name)
    }
}

/** 판매 목록 한 줄의 결과. index는 요청에서의 순서(0부터)다 */
data class ExistingSaleResult(
    val index: Int,
    val arsNo: String?,
    val stopName: String?,
    val endDate: String?,
    val outcome: ExistingSaleRowOutcome,
    val matchedStopName: String?,
    val standardStopId: String?,
    val hasActiveBooking: Boolean,
)

/** 기존 판매분 처리 결과 */
data class ExistingSaleResponse(
    val readyCount: Int,
    val createdCount: Int,
    val results: List<ExistingSaleResult>,
)
