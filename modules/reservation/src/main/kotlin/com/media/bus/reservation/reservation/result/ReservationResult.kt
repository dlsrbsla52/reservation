package com.media.bus.reservation.reservation.result

import com.media.bus.common.result.Result
import org.springframework.http.HttpStatus

/** 예약(reservation) 모듈 전용 결과 코드 Enum */
enum class ReservationResult(
    override val code: String,
    override val message: String,
    private val httpStatus: HttpStatus = HttpStatus.BAD_REQUEST,
) : Result {

    RESERVATION_NOT_FOUND("R0001", "예약 정보를 찾을 수 없습니다.", HttpStatus.NOT_FOUND),
    RESERVATION_ACCESS_DENIED("R0002", "해당 예약에 접근할 권한이 없습니다.", HttpStatus.FORBIDDEN),
    RESERVATION_ALREADY_EXISTS("R0003", "해당 정류소에 이미 진행 중인 예약이 있습니다.", HttpStatus.CONFLICT),
    RESERVATION_NOT_CANCELLABLE("R0004", "상담 전(PENDING) 상태에서만 예약을 취소할 수 있습니다."),
    RESERVATION_STATE_MISSING("R0005", "예약 상태 정보를 확인할 수 없습니다.", HttpStatus.INTERNAL_SERVER_ERROR),
    RESERVATION_INVALID_STATE_TRANSITION("R0006", "올바르지 않은 예약 상태 전이입니다."),
    STOP_ALREADY_HELD("R0007", "이미 예약이 진행 중인 정류소입니다.", HttpStatus.CONFLICT),
    STOP_UNDER_CONTRACT("R0008", "희망 계약 시작일 이후에 진행 중이거나 예정된 계약이 있는 정류소입니다.", HttpStatus.CONFLICT),
    RESERVATION_LIMIT_EXCEEDED("R0009", "동시에 진행할 수 있는 예약 수를 초과했습니다.", HttpStatus.CONFLICT),
    RESERVATION_HOLD_NOT_EXTENDABLE("R0010", "진행 중인 예약만 선점 기간을 연장할 수 있습니다."),
    RESERVATION_HOLD_INVALID_EXPIRY("R0011", "선점 만료 일시는 현재 시각 이후여야 합니다."),
    STOP_NOT_FOUND("R0012", "요청한 정류소를 찾을 수 없습니다.", HttpStatus.NOT_FOUND),
    STOP_ID_BLANK("R0013", "stopId 에 빈 값이 있습니다."),
    RESERVATION_IN_PROGRESS("R0014", "다른 예약 요청을 처리하고 있습니다. 잠시 후 다시 시도해주세요.", HttpStatus.CONFLICT),
    STOP_NOT_BOOKABLE("R0015", "부킹할 수 없는 정류장입니다.", HttpStatus.CONFLICT),
    STOP_ALREADY_BOOKED("R0016", "이미 부킹된 정류장입니다.", HttpStatus.CONFLICT),
    BOOKING_NOT_FOUND("R0017", "부킹을 찾을 수 없습니다.", HttpStatus.NOT_FOUND),
    CONTRACT_TARGET_NOT_FOUND("R0018", "계약 대상을 찾을 수 없습니다.", HttpStatus.NOT_FOUND),
    CONTRACT_TARGET_INACTIVE("R0019", "사용 중지된 계약 대상입니다.", HttpStatus.CONFLICT),
    BOOKING_UNIT_PRICE_MISSING("R0020", "단가가 정해지지 않은 정류장입니다.", HttpStatus.CONFLICT),
    BOOKING_AGENCY_MIXED("R0021", "서로 다른 회사의 부킹은 함께 확정할 수 없습니다."),
    ;

    override fun httpStatus(): HttpStatus = httpStatus
}
