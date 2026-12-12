package com.media.bus.reservation.contract.result

import com.media.bus.common.result.Result
import org.springframework.http.HttpStatus

/** 계약(contract) 도메인 전용 결과 코드 Enum */
enum class ContractResult(
    override val code: String,
    override val message: String,
    private val httpStatus: HttpStatus = HttpStatus.BAD_REQUEST,
) : Result {

    CONTRACT_NOT_FOUND("C0001", "계약 정보를 찾을 수 없습니다.", HttpStatus.NOT_FOUND),
    CONTRACT_ACCESS_DENIED("C0002", "해당 계약에 접근할 권한이 없습니다.", HttpStatus.FORBIDDEN),
    CONTRACT_INVALID_PERIOD("C0003", "계약 종료일은 시작일 이후여야 합니다.", HttpStatus.BAD_REQUEST),
    CONTRACT_PERIOD_OVERLAP("C0004", "해당 정류소에 기간이 겹치는 계약이 이미 있습니다.", HttpStatus.CONFLICT),
    CONTRACT_KEYWORD_TOO_LONG("C0005", "keyword는 100자 이하여야 합니다."),
    CONTRACT_SEARCH_INVALID_PERIOD("C0006", "contractStartFrom은 contractStartTo 이후일 수 없습니다."),
    CONTRACT_PERIOD_OPTION_REQUIRED("C0007", "계약 종료일 또는 양수인 계약 개월 수 중 하나만 지정해야 합니다."),
    CONTRACT_STOP_PRICE_REQUIRED("C0008", "정류소 단가가 등록되어 있지 않습니다. 총 계약금액을 지정해주세요."),
    CONTRACT_INVALID_AMOUNT("C0009", "총 계약금액은 0보다 크고 정수 13자리, 소수 2자리 이하여야 합니다."),
    CONTRACT_INVALID_STATE_TRANSITION("C0010", "현재 계약 상태에서는 요청한 상태로 변경할 수 없습니다.", HttpStatus.CONFLICT),
    CONTRACT_INVALID_CANCEL_REASON("C0011", "취소 사유는 계약 취소 시에만 500자 이내로 입력할 수 있습니다."),
    CONTRACT_PAYMENT_DETAILS_REQUIRE_PAID("C0012", "납부 금액과 납부 일시는 납부완료 상태에서만 입력할 수 있습니다."),
    CONTRACT_INVALID_PAID_AMOUNT("C0013", "납부 금액은 0보다 크고 정수 13자리, 소수 2자리 이하여야 합니다."),
    CONTRACT_DETAIL_NOT_FOUND("C0014", "계약 납부 정보를 찾을 수 없습니다.", HttpStatus.NOT_FOUND),
    CONTRACT_INVALID_TERM_MONTHS("C0015", "계약 개월 수는 1 이상 120 이하여야 합니다."),
    CONTRACT_PAID_STOP_REQUIRED("C0016", "유상 정류장이 하나 이상 있어야 합니다."),
    CONTRACT_INVALID_LIST_PRICE("C0017", "정류장 정가 월액은 0보다 큰 원 단위 금액이어야 합니다."),
    PRICING_POLICY_INVALID_PLAN_TERMS(
        "C0018",
        "판매 조건은 납부 방식(MONTHLY, LUMP_SUM)마다 한 번씩 지정하고, 보너스 개월은 0 이상 12 이하여야 합니다.",
    ),
    PRICING_POLICY_INVALID_DISCOUNT_TIERS(
        "C0019",
        "할인 구간은 납부 방식마다 1~20개를 최소 유상 정류장 수 1부터 오름차순으로 지정하고, 할인율은 0 이상 100 이하(소수 2자리)여야 합니다.",
    ),
    PRICING_POLICY_INVALID_VALUE(
        "C0020",
        "단기 할증 월액은 0 이상 원 단위 금액, 단기 할증 상한 개월은 0~120, 연간 무료 시안 변경은 0~100회, 해지 통보는 0~365일, 해지월 이후 청구는 0~12개월이어야 합니다.",
    ),
    PRICING_POLICY_INVALID_BENEFIT_RANGE("C0021", "혜택 적용 개월 범위는 1 이상 120 이하이고 시작 개월이 끝 개월보다 클 수 없습니다."),
    PRICING_POLICY_INVALID_EFFECTIVE_FROM("C0022", "판매 조건 적용 시작일은 내일(한국 시간) 이후여야 합니다."),
    PRICING_POLICY_NOT_FOUND("C0023", "판매 조건을 찾을 수 없습니다.", HttpStatus.NOT_FOUND),
    PRICING_POLICY_NOT_EFFECTIVE("C0024", "해당 날짜에 적용되는 판매 조건이 없습니다.", HttpStatus.CONFLICT),
    PRICING_POLICY_ALREADY_EFFECTIVE("C0025", "적용이 시작된 판매 조건은 수정하거나 삭제할 수 없습니다.", HttpStatus.CONFLICT),
    PRICING_POLICY_DUPLICATE_EFFECTIVE_FROM("C0026", "같은 적용 시작일의 판매 조건이 이미 있습니다.", HttpStatus.CONFLICT),
    PRICING_POLICY_SURCHARGE_OVERLAPS_BENEFIT(
        "C0027",
        "단기 할증이 붙는 계약 개월 범위와 혜택 개월 범위는 겹칠 수 없습니다. 단기 할증 상한 개월을 혜택 최소 개월보다 작게 지정하세요.",
    ),
    ;

    override fun httpStatus(): HttpStatus = httpStatus
}
