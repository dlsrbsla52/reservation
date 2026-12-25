package com.media.bus.campaign.result

import com.media.bus.common.result.Result
import org.springframework.http.HttpStatus

/** 보고서·소재 결과 코드(`G` 접두사) */
enum class CampaignResult(
    override val code: String,
    override val message: String,
    private val httpStatus: HttpStatus = HttpStatus.BAD_REQUEST,
) : Result {

    KIT_NO_STOPS("G0001", "키트 설정에 넣을 정류장이 없습니다."),
    KIT_INVALID_STOP_ID("G0002", "표준 정류소 ID(9자리 숫자)가 아닌 정류장이 있습니다."),
    KIT_INVALID_ARS("G0003", "정류장 번호(ARS 5자리 숫자)가 올바르지 않은 정류장이 있습니다."),
    KIT_ARS_SHARED(
        "G0004",
        "같은 정류장 번호(ARS)를 쓰는 다른 정류장이 있어 키트 설정을 내보낼 수 없습니다. 키트가 ARS로 정류장을 묶어 다른 정류장 자료가 섞입니다.",
        HttpStatus.CONFLICT,
    ),
    KIT_INVALID_COORDINATE("G0005", "정류장 좌표가 국내 범위(위도 33~39, 경도 124~132)를 벗어났습니다. 위도·경도가 뒤바뀌었는지 확인해주세요."),
    KIT_INVALID_PERIOD("G0006", "노출 기간이나 개월 수가 올바르지 않습니다."),
    KIT_LIFEPOP_STOP_NOT_IN_BUNDLE("G0007", "생활인구를 볼 정류장이 계약 묶음에 없습니다."),
    KIT_INVALID_AMOUNT("G0008", "광고비는 0 이상이어야 합니다."),
    KIT_CUSTOMER_REQUIRED("G0009", "고객 이름과 주소가 필요합니다."),
    STORAGE_NOT_CONFIGURED("G0010", "보고서·소재 저장소 설정이 없습니다.", HttpStatus.INTERNAL_SERVER_ERROR),
    STORAGE_ERROR("G0011", "보고서·소재 저장소 요청에 실패했습니다.", HttpStatus.INTERNAL_SERVER_ERROR),
    STORAGE_INVALID_RANGE("G0012", "저장소에서 읽을 범위가 올바르지 않습니다.", HttpStatus.INTERNAL_SERVER_ERROR),
    KIT_UNSAFE_TEXT("G0013", "고객 이름·주소·비고·정류장 이름에는 <, >, \" 를 쓸 수 없습니다."),
    STORAGE_INVALID_KEY("G0014", "저장소에 올릴 수 없는 객체 키입니다.", HttpStatus.INTERNAL_SERVER_ERROR),
    UPLOAD_SIZE_OUT_OF_RANGE("G0015", "올릴 파일 크기가 허용 범위를 벗어났습니다."),
    KIT_INVALID_HOSPITAL_COORDINATE("G0016", "병원 좌표가 국내 범위(위도 33~39, 경도 124~132)를 벗어났습니다. 보고 프로필의 위도·경도를 확인해주세요."),
    KIT_FEE_WITHOUT_PAID_STOP("G0017", "유료 정류장이 없는데 광고비가 있습니다. 무상 여부나 금액을 확인해주세요."),
    ;

    override fun httpStatus(): HttpStatus = httpStatus
}
