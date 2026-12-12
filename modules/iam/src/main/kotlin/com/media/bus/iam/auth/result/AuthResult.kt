package com.media.bus.iam.auth.result

import com.media.bus.common.result.Result
import org.springframework.http.HttpStatus

/** 인증 모듈 전용 결과 코드 Enum */
enum class AuthResult(
    override val code: String,
    override val message: String,
    private val httpStatus: HttpStatus = HttpStatus.BAD_REQUEST,
) : Result {

    ROLE_NOT_FOUND("A0001", "역할 정보를 찾을 수 없습니다.", HttpStatus.NOT_FOUND),
    ADMIN_TYPE_REQUIRED("A0002", "어드민 계정 유형만 생성 가능합니다."),
    VERIFY_REQUIRED("A0003", "2차 본인 인증이 필요합니다."),
    PERMISSION_NOT_FOUND("A0004", "권한 정보를 찾을 수 없습니다.", HttpStatus.NOT_FOUND),
    ROLE_PERMISSION_ALREADY_EXISTS("A0005", "해당 역할에 이미 할당된 권한입니다.", HttpStatus.CONFLICT),
    ROLE_PERMISSION_NOT_FOUND("A0006", "역할에 해당 권한이 할당되어 있지 않습니다.", HttpStatus.NOT_FOUND),
    MEMBER_ROLE_NOT_FOUND("A0007", "회원에게 할당된 역할이 없습니다.", HttpStatus.NOT_FOUND),
    PASSWORD_RESET_TOKEN_INVALID("A0008", "유효하지 않거나 만료된 비밀번호 초기화 토큰입니다."),
    PASSWORD_RESET_IDENTIFIER_REQUIRED("A0009", "로그인 아이디 또는 이메일 중 하나를 입력해주세요."),
    MEMBER_NOT_FOUND("A0010", "회원을 찾을 수 없습니다.", HttpStatus.NOT_FOUND),
    CANNOT_SUSPEND_SELF("A0011", "자기 자신의 계정은 정지할 수 없습니다."),
    MEMBER_NOT_ACTIVE("A0013", "활성 상태가 아닌 회원입니다."),
    MEMBER_NOT_SUSPENDED("A0014", "정지 상태가 아닌 회원은 정지 해제할 수 없습니다."),
    CURRENT_PASSWORD_MISMATCH("A0015", "현재 비밀번호가 일치하지 않습니다.", HttpStatus.UNAUTHORIZED),
    NEW_PASSWORD_SAME_AS_CURRENT("A0016", "새 비밀번호가 현재 비밀번호와 동일합니다."),
    COMMISSION_NOT_FOUND("A0017", "영업사원의 정산 비율 정보를 찾을 수 없습니다.", HttpStatus.NOT_FOUND),
    COMMISSION_ALREADY_EXISTS("A0018", "이미 정산 비율이 등록된 영업사원입니다.", HttpStatus.CONFLICT),
    ADMIN_SITE_LOGIN_REQUIRED("A0019", "관리자 계정은 관리자 사이트에서 로그인해주세요.", HttpStatus.FORBIDDEN),
    ADMIN_ACCOUNT_REQUIRED("A0020", "관리자 계정만 로그인할 수 있습니다.", HttpStatus.FORBIDDEN),
    LOGIN_ID_LOOKUP_RATE_LIMITED("A0022", "아이디 찾기 요청이 너무 많습니다. 잠시 후 다시 시도해주세요.", HttpStatus.TOO_MANY_REQUESTS),
    STOP_PRICE_LOOKUP_KEY_REQUIRED("A0023", "pk, stopId, stopName 중 하나는 필수입니다."),
    CONTRACT_KEYWORD_TOO_LONG("A0024", "keyword는 100자 이하여야 합니다."),
    CONTRACT_SEARCH_INVALID_PERIOD("A0025", "contractStartFrom은 contractStartTo 이후일 수 없습니다."),
    UNKNOWN_ROLE_NAME("A0026", "회원 역할을 해석할 수 없습니다.", HttpStatus.INTERNAL_SERVER_ERROR),
    FIND_ME_KEY_REQUIRED("A0027", "이름과 phoneNumber 또는 email 중 하나는 필수입니다."),
    RATE_LIMIT_UNAVAILABLE("A0028", "호출 제한을 확인할 수 없습니다.", HttpStatus.INTERNAL_SERVER_ERROR),
    INVALID_CONTRACT_MANAGER("A0029", "활성 상태인 관리자만 영업 담당자로 지정할 수 있습니다."),
    EMAIL_CHANGE_NOT_ALLOWED("A0030", "이메일은 변경할 수 없습니다."),
    LOGIN_REQUIRED("A0031", "로그인이 필요합니다.", HttpStatus.UNAUTHORIZED),
    SITE_HEADER_REQUIRED("A0032", "요청한 사이트를 확인할 수 없습니다.", HttpStatus.FORBIDDEN),
    RATE_LIMITED("A0033", "요청이 너무 많습니다. 잠시 후 다시 시도해주세요.", HttpStatus.TOO_MANY_REQUESTS),
    PASSWORD_CHANGE_REQUIRED("A0034", "비밀번호를 먼저 변경해주세요.", HttpStatus.FORBIDDEN),
    SALES_AGENCY_NOT_FOUND("A0035", "대행사를 찾을 수 없습니다.", HttpStatus.NOT_FOUND),
    SALES_AGENCY_NAME_DUPLICATED("A0036", "같은 이름의 대행사가 이미 있습니다.", HttpStatus.CONFLICT),
    SELLER_NOT_ACTIVE_ADMIN("A0037", "활성 상태인 관리자에게만 판매자 유형을 지정할 수 있습니다."),
    SELLER_TYPE_PERIOD_OVERLAP("A0038", "이미 등록된 판매자 유형 기간과 겹칩니다. 새 기간은 마지막 기간의 시작일 뒤에서 시작해야 합니다.", HttpStatus.CONFLICT),
    INVALID_EFFECTIVE_PERIOD("A0039", "적용 종료일은 시작일보다 앞설 수 없습니다."),
    EFFECTIVE_FROM_BEFORE_OPEN_MONTH("A0040", "적용 시작일은 이번 달 1일(한국 날짜) 이후여야 합니다."),
    COMMISSION_RATE_TABLE_FIELD_REQUIRED("A0041", "급여형 요율표는 하위 구간 개수, 하위 구간 요율, 할증 자치구 개수 포함 여부가 필요합니다."),
    COMMISSION_RATE_TABLE_FIELD_NOT_ALLOWED("A0042", "인센티브형 요율표에는 하위 구간 칸을 넣을 수 없습니다."),
    PREMIUM_DISTRICT_DUPLICATED("A0043", "할증 자치구 목록에 같은 자치구가 두 번 들어 있습니다."),
    SELLER_TYPE_PERIOD_NOT_FOUND("A0044", "판매자 유형 기간을 찾을 수 없습니다.", HttpStatus.NOT_FOUND),
    SELLER_TYPE_PERIOD_NOT_LAST("A0045", "마지막 판매자 유형 기간만 취소할 수 있습니다.", HttpStatus.CONFLICT),
    SELLER_TYPE_PERIOD_IN_CLOSED_MONTH("A0046", "이번 달 1일(한국 날짜) 전에 시작한 판매자 유형 기간은 취소할 수 없습니다.", HttpStatus.CONFLICT),
    COMMISSION_POLICY_VERSIONS_EMPTY("A0047", "인센티브형 요율표, 급여형 요율표, 할증 자치구 목록 중 하나 이상을 보내주세요."),
    PREMIUM_DISTRICT_REGION_INVALID("A0048", "할증 자치구는 사용 중인 시군구 코드(5자리)와 그 상위 시도 코드(2자리)로 보내주세요."),
    ;

    override fun httpStatus(): HttpStatus = httpStatus
}
