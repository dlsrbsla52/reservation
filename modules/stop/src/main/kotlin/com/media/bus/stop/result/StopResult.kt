package com.media.bus.stop.result

import com.media.bus.common.result.Result
import com.media.bus.stop.entity.enums.StopType
import org.springframework.http.HttpStatus

/** 정류소 도메인 결과 코드(`S` 접두사). */
enum class StopResult(
    override val code: String,
    override val message: String,
    private val httpStatus: HttpStatus = HttpStatus.BAD_REQUEST,
) : Result {

    INVALID_LONGITUDE("S0001", "경도(xCrd) 값이 올바르지 않습니다."),
    INVALID_LATITUDE("S0002", "위도(yCrd) 값이 올바르지 않습니다."),
    BULK_REGISTER_IN_PROGRESS("S0003", "정류소 일괄 등록이 이미 진행 중입니다. 완료 후 다시 시도해주세요.", HttpStatus.CONFLICT),
    STOP_NAME_RESULT_LIMIT_EXCEEDED("S0004", "정류소 이름 조회는 최대 100건입니다. keyword와 페이지 조회를 사용해주세요."),
    INVALID_PAGE_REQUEST("S0005", "page는 0 이상, size는 1~100, keyword는 200자 이하여야 합니다."),
    STOP_NOT_FOUND("S0006", "정류소를 찾을 수 없습니다.", HttpStatus.NOT_FOUND),
    STOP_PRICE_ALREADY_EXISTS("S0007", "이미 등록된 정류소 단가입니다.", HttpStatus.CONFLICT),
    STOP_PRICE_NOT_FOUND("S0008", "등록된 정류소 단가가 없습니다.", HttpStatus.NOT_FOUND),
    STOP_ALREADY_EXISTS("S0009", "이미 등록된 정류장입니다.", HttpStatus.CONFLICT),
    SEOUL_API_PARSE_FAIL("S0010", "서울 공공 API 응답을 파싱할 수 없습니다.", HttpStatus.INTERNAL_SERVER_ERROR),
    SEOUL_API_ERROR("S0011", "서울 공공 API가 오류를 반환했습니다.", HttpStatus.INTERNAL_SERVER_ERROR),
    INVALID_BOUNDS_LATITUDE("S0012", "swLat은 neLat보다 클 수 없습니다."),
    INVALID_BOUNDS_LONGITUDE("S0013", "swLng은 neLng보다 클 수 없습니다. (날짜변경선을 넘는 영역은 지원하지 않습니다)"),
    INVALID_STOP_NAME_KEYWORD("S0014", "정류소 이름은 공백이 아닌 200자 이하여야 합니다."),
    SEARCH_KEY_REQUIRED("S0015", "유효한 값을 전달해주세요."),
    UNKNOWN_STOP_TYPE("S0016", "알 수 없는 정류소 유형입니다.", HttpStatus.INTERNAL_SERVER_ERROR),
    INVALID_STOP_TYPE_FILTER("S0017", "알 수 없는 정류소 유형입니다. 가능한 값: " + StopType.entries.joinToString(", ") { it.name }),
    INVALID_STANDARD_STOP_ID("S0018", "정류소 ID(stopId)는 9자리 숫자 표준 정류소 ID여야 합니다. 5자리 정류장 번호는 arsNo로 보내주세요."),
    INVALID_ARS_NO("S0019", "정류장 번호(arsNo)는 5자리 숫자여야 합니다."),
    BULK_REGISTER_ALL_REJECTED("S0020", "공공 API의 정류소 행이 모두 형식 검사에서 거부돼 일괄 등록에 실패했습니다.", HttpStatus.INTERNAL_SERVER_ERROR),
    REGION_NOT_FOUND("S0021", "지역을 찾을 수 없습니다.", HttpStatus.NOT_FOUND),
    INVALID_REGION_CODE("S0022", "지역 코드는 시도 2자리 또는 시군구 5자리 숫자여야 합니다. parentCode는 시도 2자리입니다."),
    GRADE_TABLE_NOT_FOUND("S0023", "등급표를 찾을 수 없습니다.", HttpStatus.NOT_FOUND),
    GRADE_TABLE_NOT_DRAFT("S0024", "준비 중인 등급표만 바꾸거나 지울 수 있습니다.", HttpStatus.CONFLICT),
    GRADE_TABLE_NOT_ACTIVATABLE("S0025", "적용할 수 없는 등급표입니다. 확인 결과의 오류를 먼저 고쳐주세요.", HttpStatus.CONFLICT),
    INVALID_IMPORT_ROW_COUNT("S0026", "한 번에 1줄 이상 1,000줄 이하로 보내주세요."),
    ROUTE_FILE_IMPORT_CONFLICT("S0027", "다른 요청과 겹쳤습니다. 다시 올려 주세요.", HttpStatus.CONFLICT),
    GRADE_PRICE_DUPLICATED("S0028", "같은 등급과 적용 시작일의 단가가 이미 있습니다.", HttpStatus.CONFLICT),
    GRADE_PRICE_ALREADY_STARTED("S0029", "이미 적용을 시작한 단가는 지울 수 없습니다.", HttpStatus.CONFLICT),
    GRADE_PRICE_NOT_FOUND("S0030", "등급별 단가를 찾을 수 없습니다.", HttpStatus.NOT_FOUND),
    ;

    override fun httpStatus(): HttpStatus = httpStatus
}
